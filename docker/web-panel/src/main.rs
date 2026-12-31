// SPDX-License-Identifier: GPL-3.0-or-later
//! Interactive web viewer for ikernel's panel link (port 27042).
//!
//! Rust implementation of docker/web-panel.py: same wire protocol, same
//! endpoints, same validation rules — decoded, resized and JPEG-encoded
//! without the per-frame Python allocation churn, and without encoding at
//! all while no consumer has been seen recently.

use serde_json::{Map, Value};
use std::io::{BufRead, BufReader, BufWriter, Read, Write};
use std::net::{TcpListener, TcpStream};
use std::sync::atomic::{AtomicBool, AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Condvar, Mutex};
use std::time::{Duration, Instant, SystemTime, UNIX_EPOCH};

const FRAME: u32 = 0x42464449;
const POWER: u32 = 0x57504449;
const TOUCH: u32 = 0x43544449;
const KEY: u32 = 0x594B4449;

const KEY_CODES: &[(&str, (u32, u32))] = &[
    ("power", (0x0C, 0x30)),
    ("volup", (0x0C, 0xE9)),
    ("voldown", (0x0C, 0xEA)),
    ("home", (0x0C, 0x40)),
];

/// Same bound as tools/panel.py; a bogus frame header must not make us
/// wait for (or allocate) gigabytes before the connection is torn down.
const MAX_FRAME_BYTES: u64 = 64 << 20;
const MAX_CONTROL_BODY: usize = 1 << 20;
/// While no stream or /frame.jpg consumer has been seen for this long the
/// panel thread skips decode/encode work entirely and only tracks state.
const CONSUMER_WINDOW: Duration = Duration::from_secs(2);

const HTML_PAGE: &str = include_str!("../viewer.html");

// ---------------------------------------------------------------- config
//
// Every limit below is a default: the CLI flag of the same name, else the
// environment variable, overrides it (`--max-viewers` / IDROID_WEB_PANEL_MAX_VIEWERS).
// They are read once in main and frozen here, so a running viewer cannot change
// its own limits mid-stream, and /api/metrics can report what is in force.

struct Config {
    panel_host: String,
    panel_port: u16,
    listen_host: String,
    listen_port: u16,
    /// Concurrent MJPEG streams allowed. Each costs a thread, so a tab that keeps
    /// reconnecting must not grow the process without bound; past this the
    /// request is refused with a plain 503 instead of being queued.
    max_viewers: usize,
    /// A viewer that stops reading fills the socket buffer and would block the
    /// thread in write_all forever; its stream is dropped after this long without
    /// a completed write, which the frontend already handles as a reconnect.
    write_timeout: Duration,
    /// Width every viewer frame is downscaled to; the height follows the source.
    viewer_max_width: u32,
    jpeg_quality: i32,
}

static CONF: std::sync::OnceLock<Config> = std::sync::OnceLock::new();

/// The limits in force. main() sets them before any thread starts; the fallback
/// only exists so a unit test can call the pipeline without a command line.
fn conf() -> &'static Config {
    CONF.get_or_init(|| Config {
        panel_host: "127.0.0.1".to_string(),
        panel_port: 27042,
        listen_host: "0.0.0.0".to_string(),
        listen_port: 8080,
        max_viewers: 8,
        write_timeout: Duration::from_secs(5),
        viewer_max_width: 720,
        jpeg_quality: 82,
    })
}

// ------------------------------------------------------------- counters
//
// The process-wide numbers /api/metrics reports and the shutdown flag the
// signal handler sets. Atomics rather than state-lock fields: the encoder
// thread, every viewer thread and the signal handler all touch them.

static SHUTDOWN: AtomicBool = AtomicBool::new(false);
static VIEWERS: AtomicUsize = AtomicUsize::new(0);
static FRAMES_IN: AtomicU64 = AtomicU64::new(0);
static FRAMES_ENCODED: AtomicU64 = AtomicU64::new(0);
static FRAMES_DROPPED: AtomicU64 = AtomicU64::new(0);
static BYTES_OUT: AtomicU64 = AtomicU64::new(0);
static REFUSED_VIEWERS: AtomicU64 = AtomicU64::new(0);
/// Encode cost, so a report can say what one frame costs without a profiler.
static ENCODE_NS: AtomicU64 = AtomicU64::new(0);
static ENCODE_LAST_NS: AtomicU64 = AtomicU64::new(0);
/// Viewers whose stream was closed by the write timeout (a suspended tab).
static WRITE_TIMEOUTS: AtomicU64 = AtomicU64::new(0);
/// Viewers that closed their side first (a reload, a closed tab).
static VIEWER_DISCONNECTS: AtomicU64 = AtomicU64::new(0);
/// Connections open right now, streams and one-shot requests alike.
static CONNS: AtomicUsize = AtomicUsize::new(0);
static STARTED: Mutex<Option<Instant>> = Mutex::new(None);

fn uptime() -> Duration {
    let start = *STARTED.lock().unwrap();
    start.map(|s| s.elapsed()).unwrap_or_default()
}

// ---------------------------------------------------------------- state

struct State {
    connected: bool,
    power: bool,
    width: u32,
    height: u32,
    frames: u64,
    /// Raw copy of the latest frame, kept so a consumer attaching while
    /// the screen is static can still get a fresh JPEG without waiting
    /// for the next frame the kernel sends. Shared (Arc) so the encoder
    /// thread can hand it over without a copy under the state lock.
    rgba: Arc<Vec<u8>>,
    jpeg: Option<Arc<Vec<u8>>>,
    jpeg_seq: u64,
}

/// A frame waiting to be encoded. Ownership of the raw buffer travels
/// with the job: reader -> pending -> encoder thread -> (as `rgba`)
/// back to the pool, so the 12 MB payload is never copied.
struct Job {
    rgba: Vec<u8>,
    w: u32,
    h: u32,
    seq: u64,
}

/// Decouples frame reception from encoding. The reader thread only
/// recv()s and hands buffers over; this side always keeps the newest
/// pending frame (coalescing), so when the encoder cannot keep up the
/// viewers still see the freshest frame instead of falling behind.
struct Encoder {
    pending: Mutex<Option<Job>>,
    cv: Condvar,
    pool: Mutex<Vec<Vec<u8>>>,
}

impl Encoder {
    fn submit(&self, job: Job) {
        let mut p = self.pending.lock().unwrap();
        // A frame still waiting here is stale the moment a newer one
        // arrives: recycle its buffer and keep only the newest.
        if let Some(old) = p.take() {
            FRAMES_DROPPED.fetch_add(1, Ordering::Relaxed);
            self.recycle(old.rgba);
        }
        *p = Some(job);
        self.cv.notify_one();
    }

    fn take(&self) -> Job {
        let mut p = self.pending.lock().unwrap();
        loop {
            if let Some(j) = p.take() {
                return j;
            }
            p = self.cv.wait(p).unwrap();
        }
    }

    fn queued(&self) -> bool {
        self.pending.lock().unwrap().is_some()
    }

    fn recycle(&self, buf: Vec<u8>) {
        let mut pool = self.pool.lock().unwrap();
        if pool.len() < 4 {
            pool.push(buf);
        }
    }

    fn acquire(&self, size: usize) -> Vec<u8> {
        let mut pool = self.pool.lock().unwrap();
        for (i, v) in pool.iter().enumerate() {
            if v.capacity() >= size {
                let mut v = pool.swap_remove(i);
                v.clear();
                v.resize(size, 0);
                return v;
            }
        }
        vec![0u8; size]
    }
}

struct Bridge {
    st: Mutex<State>,
    cv: Condvar,
    sock: Mutex<Option<TcpStream>>,
    send_lock: Mutex<()>,
    input_lock: Mutex<()>,
    last_consumer: Mutex<Instant>,
    enc: Encoder,
    /// Single flight for the lazy catch-up encode. Without it, N viewers
    /// attaching to a static screen encode the same stored frame N times: each
    /// one checks "the newest JPEG predates the newest frame" under the state
    /// lock, and all of them see it before any of them stores the result.
    catchup: Mutex<()>,
}

impl Bridge {
    fn new() -> Self {
        Bridge {
            st: Mutex::new(State {
                connected: false,
                power: true,
                width: 0,
                height: 0,
                frames: 0,
                rgba: Arc::new(Vec::new()),
                jpeg: None,
                jpeg_seq: 0,
            }),
            cv: Condvar::new(),
            sock: Mutex::new(None),
            send_lock: Mutex::new(()),
            input_lock: Mutex::new(()),
            last_consumer: Mutex::new(Instant::now() - CONSUMER_WINDOW),
            enc: Encoder {
                pending: Mutex::new(None),
                cv: Condvar::new(),
                pool: Mutex::new(Vec::new()),
            },
            catchup: Mutex::new(()),
        }
    }

    fn note_consumer(&self) {
        *self.last_consumer.lock().unwrap() = Instant::now();
    }

    fn consumer_recent(&self) -> bool {
        self.last_consumer.lock().unwrap().elapsed() < CONSUMER_WINDOW
    }

    /// Send raw bytes to the panel link. Mirrors PanelBridge.send_raw.
    fn send_raw(&self, data: &[u8]) -> bool {
        let mut guard = self.sock.lock().unwrap();
        let Some(s) = guard.as_mut() else { return false };
        let _send = self.send_lock.lock().unwrap();
        s.write_all(data).is_ok()
    }

    fn touch(&self, phase: u32, x: f64, y: f64) -> bool {
        let _input = self.input_lock.lock().unwrap();
        self.send_raw(&pack_touch(phase, x, y))
    }

    fn key(&self, name: &str) -> bool {
        let Some((page, usage)) = KEY_CODES.iter().find(|(n, _)| *n == name).map(|(_, c)| *c)
        else {
            return false;
        };
        let _input = self.input_lock.lock().unwrap();
        if !self.send_raw(&pack_key(page, usage, 1)) {
            return false;
        }
        std::thread::sleep(Duration::from_millis(60));
        self.send_raw(&pack_key(page, usage, 0))
    }

    fn swipe(&self, x0: f64, y0: f64, x1: f64, y1: f64, duration: f64) {
        let duration = 0.02f64.max(duration.min(5.0));
        let steps = 2usize.max((duration * 60.0) as usize);
        let _input = self.input_lock.lock().unwrap();
        if !self.send_raw(&pack_touch(0, x0, y0)) {
            return;
        }
        for i in 1..=steps {
            let t = i as f64 / steps as f64;
            std::thread::sleep(Duration::from_secs_f64(duration / steps as f64));
            self.send_raw(&pack_touch(1, x0 + (x1 - x0) * t, y0 + (y1 - y0) * t));
        }
        self.send_raw(&pack_touch(2, x1, y1));
    }
}

fn pack_touch(phase: u32, x: f64, y: f64) -> [u8; 20] {
    let mut b = [0u8; 20];
    b[0..4].copy_from_slice(&TOUCH.to_le_bytes());
    b[4..8].copy_from_slice(&1u32.to_le_bytes()); // finger
    b[8..12].copy_from_slice(&phase.to_le_bytes());
    b[12..16].copy_from_slice(&(x as f32).to_le_bytes());
    b[16..20].copy_from_slice(&(y as f32).to_le_bytes());
    b
}

fn pack_key(page: u32, usage: u32, down: u32) -> [u8; 20] {
    let mut b = [0u8; 20];
    b[0..4].copy_from_slice(&KEY.to_le_bytes());
    b[4..8].copy_from_slice(&page.to_le_bytes());
    b[8..12].copy_from_slice(&usage.to_le_bytes());
    b[12..16].copy_from_slice(&down.to_le_bytes());
    b[16..20].copy_from_slice(&0u32.to_le_bytes());
    b
}

// ------------------------------------------------------- frame pipeline

/// Separable triangle-filter downscale weights (PIL `BILINEAR` semantics
/// for the downscale case): kernel support grows with the step so the
/// result is properly low-pass filtered, not just point-sampled.
struct Weights {
    /// First source pixel the output taps read.
    start: Vec<usize>,
    /// Offset of this output's coefficients inside the flat `coeff` array.
    offset: Vec<usize>,
    coeff: Vec<f32>,
    count: Vec<usize>,
}

fn build_weights(sw: usize, dw: usize) -> Weights {
    let step = sw as f64 / dw as f64;
    let mut w = Weights {
        start: Vec::with_capacity(dw),
        offset: Vec::with_capacity(dw),
        coeff: Vec::new(),
        count: Vec::with_capacity(dw),
    };
    for x in 0..dw {
        let center = (x as f64 + 0.5) * step - 0.5;
        let lo = ((center - step).ceil().max(0.0) as i64) as usize;
        let hi = ((center + step).floor().max(0.0) as i64).min(sw as i64 - 1) as usize;
        let hi = hi.max(lo);
        w.start.push(lo);
        w.offset.push(w.coeff.len());
        let mut sum = 0f32;
        let mut co = Vec::with_capacity(hi - lo + 1);
        for s in lo..=hi {
            let d = ((s as f64 - center) / step) as f32;
            let c = (1.0 - d.abs()).max(0.0);
            co.push(c);
            sum += c;
        }
        for c in &mut co {
            *c /= sum;
        }
        w.count.push(hi - lo + 1);
        w.coeff.extend_from_slice(&co);
    }
    w
}

/// RGBA framebuffer -> RGB, downscaled to (dw, dh) with a separable
/// triangle filter. `tmp` is scratch reused across frames. Both passes
/// are row-independent and run on the thread pool (rows are disjoint, so
/// no synchronisation beyond scope joins is needed).
fn strip_and_resize(
    src: &[u8],
    sw: usize,
    sh: usize,
    dw: usize,
    dh: usize,
    tmp: &mut Vec<u8>,
) -> Vec<u8> {
    let wx = build_weights(sw, dw);
    tmp.clear();
    tmp.resize(dw * sh * 3, 0);
    parallel_rows(sh, dw * 3, tmp, &|y0, y1, chunk| {
        for i in 0..(y1 - y0) {
            let y = y0 + i;
            let src_row = &src[y * sw * 4..(y + 1) * sw * 4];
            let dst_row = &mut chunk[i * dw * 3..(i + 1) * dw * 3];
            resize_row(src_row, sw, dw, &wx, dst_row);
        }
    });
    let wy = build_weights(sh, dh);
    let mut out = vec![0u8; dw * dh * 3];
    parallel_rows(dh, dw * 3, &mut out, &|y0, y1, chunk| {
        for i in 0..(y1 - y0) {
            let y2 = y0 + i;
            let (off, n) = (wy.offset[y2], wy.count[y2]);
            let co = &wy.coeff[off..off + n];
            let lo = wy.start[y2];
            let dst_row = &mut chunk[i * dw * 3..(i + 1) * dw * 3];
            for x in 0..dw {
                let (mut r, mut g, mut b) = (0f32, 0f32, 0f32);
                for (k, c) in co.iter().enumerate() {
                    let px = ((lo + k) * dw + x) * 3;
                    r += tmp[px] as f32 * c;
                    g += tmp[px + 1] as f32 * c;
                    b += tmp[px + 2] as f32 * c;
                }
                let o = x * 3;
                dst_row[o] = r as u8;
                dst_row[o + 1] = g as u8;
                dst_row[o + 2] = b as u8;
            }
        }
    });
    out
}

/// One horizontal resample row: RGBA source (stride 4) -> RGB (stride 3).
fn resize_row(src_row: &[u8], _sw: usize, dw: usize, wx: &Weights, dst_row: &mut [u8]) {
    for x in 0..dw {
        let (off, n) = (wx.offset[x], wx.count[x]);
        let co = &wx.coeff[off..off + n];
        let lo = wx.start[x];
        let (mut r, mut g, mut b) = (0f32, 0f32, 0f32);
        for (k, c) in co.iter().enumerate() {
            let px = (lo + k) * 4;
            r += src_row[px] as f32 * c;
            g += src_row[px + 1] as f32 * c;
            b += src_row[px + 2] as f32 * c;
        }
        let o = x * 3;
        dst_row[o] = r as u8;
        dst_row[o + 1] = g as u8;
        dst_row[o + 2] = b as u8;
    }
}

/// Run `f(y0, y1, chunk)` over disjoint row chunks of `buf` on one thread
/// per chunk. Row work is independent, so this is plain fork/join with
/// scope joins.
fn parallel_rows<T: Send>(
    rows: usize,
    stride: usize,
    buf: &mut [T],
    f: &(impl Fn(usize, usize, &mut [T]) + Sync),
) {
    let threads = std::thread::available_parallelism()
        .map(|n| n.get())
        .unwrap_or(1)
        .min(rows);
    if threads <= 1 {
        f(0, rows, buf);
        return;
    }
    let chunk = rows.div_ceil(threads);
    let mut rest: &mut [T] = buf;
    let mut handled = 0usize;
    std::thread::scope(|s| {
        for _ in 0..threads {
            let n = chunk.min(rows - handled);
            if n == 0 {
                break;
            }
            let (head, tail) = rest.split_at_mut(n * stride);
            rest = tail;
            let y0 = handled;
            handled += n;
            s.spawn(move || f(y0, y0 + n, head));
        }
    });
}

/// RGBA framebuffer -> JPEG (downscaled to 720 px wide when larger).
/// libjpeg-turbo does the colour conversion (it eats RGBA/RGB directly,
/// dropping alpha) and the encoding at quality 82, 4:2:0 — the same
/// parameters PIL's `save(format="JPEG", quality=82)` produced before.
/// `tmp` is the downscale scratch buffer, reused across frames.
fn encode_frame(rgba: &[u8], w: u32, h: u32, out: &mut Vec<u8>, tmp: &mut Vec<u8>) {
    out.clear();
    COMPRESSOR.with(|cell| {
        let mut encoder = cell.borrow_mut();
        let maxw = conf().viewer_max_width;
        if w <= maxw {
            let image = turbojpeg::Image {
                pixels: rgba,
                width: w as usize,
                pitch: w as usize * 4,
                height: h as usize,
                format: turbojpeg::PixelFormat::RGBA,
            };
            if let Ok(jpg) = encoder.compress_to_vec(image) {
                *out = jpg;
            }
            return;
        }
        let dw = conf().viewer_max_width as usize;
        let dh = (h as f64 * conf().viewer_max_width as f64 / w as f64) as usize;
        if dw == 0 || dh == 0 {
            return;
        }
        let rgb = strip_and_resize(rgba, w as usize, h as usize, dw, dh, tmp);
        let image = turbojpeg::Image {
            pixels: &rgb[..],
            width: dw,
            pitch: dw * 3,
            height: dh,
            format: turbojpeg::PixelFormat::RGB,
        };
        if let Ok(jpg) = encoder.compress_to_vec(image) {
            *out = jpg;
        }
    });
}

thread_local! {
    static COMPRESSOR: std::cell::RefCell<turbojpeg::Compressor> =
        std::cell::RefCell::new(new_compressor());
}

fn new_compressor() -> turbojpeg::Compressor {
    let mut c = turbojpeg::Compressor::new().expect("turbojpeg init");
    c.set_quality(conf().jpeg_quality);
    c.set_subsamp(turbojpeg::Subsamp::Sub2x2);
    c
}

/// Reconnect loop reading panel records. FRAME records update dimensions
/// and (when a consumer is recent) the JPEG; POWER records the screen
/// state; unknown records carry no payload and are ignored, as in the
/// Python implementation.
fn panel_loop(bridge: Arc<Bridge>, host: String, port: u16) {
    loop {
        let s = match connect_with_timeout(&host, port, Duration::from_secs(5)) {
            Ok(s) => s,
            Err(_) => {
                std::thread::sleep(Duration::from_secs(1));
                continue;
            }
        };
        let _ = s.set_nodelay(true);
        let mut reader =
            BufReader::with_capacity(1 << 20, match s.try_clone() {
                Ok(r) => r,
                Err(_) => {
                    std::thread::sleep(Duration::from_secs(1));
                    continue;
                }
            });
        {
            let mut guard = bridge.sock.lock().unwrap();
            *guard = Some(s);
        }
        {
            let mut st = bridge.st.lock().unwrap();
            st.connected = true;
            bridge.cv.notify_all();
        }
        let result = read_records(&mut reader, &bridge);
        {
            let mut guard = bridge.sock.lock().unwrap();
            *guard = None;
        }
        {
            let mut st = bridge.st.lock().unwrap();
            st.connected = false;
        }
        if let Err(e) = result {
            eprintln!("[web-panel] panel link: {e}");
        }
        std::thread::sleep(Duration::from_secs(1));
    }
}

fn connect_with_timeout(host: &str, port: u16, timeout: Duration) -> std::io::Result<TcpStream> {
    let addrs: Vec<_> = std::net::ToSocketAddrs::to_socket_addrs(&(host, port))?.collect();
    let mut last_err = None;
    for a in addrs {
        match TcpStream::connect_timeout(&a, timeout) {
            Ok(s) => return Ok(s),
            Err(e) => last_err = Some(e),
        }
    }
    Err(last_err.unwrap_or_else(|| std::io::Error::other("no address")))
}

fn read_records(
    reader: &mut BufReader<TcpStream>,
    bridge: &Bridge,
) -> Result<(), std::io::Error> {
    let mut hdr = [0u8; 16];
    loop {
        reader.read_exact(&mut hdr)?;
        let (magic, a, b, _c) = unpack4(&hdr);
        if magic == POWER {
            let mut st = bridge.st.lock().unwrap();
            st.power = a != 0;
            continue;
        }
        if magic != FRAME {
            continue;
        }
        let size = a as u64 * b as u64 * 4;
        if a == 0 || b == 0 || size > MAX_FRAME_BYTES {
            return Err(std::io::Error::other(format!(
                "invalid panel frame dimensions: {a}x{b}"
            )));
        }
        // Receive into a pooled buffer, then hand it to the encoder
        // thread by ownership. The reader never touches megabytes of
        // memcpy beyond the recv itself, so a slow encode cannot stall
        // reception (the encoder coalesces to the newest frame).
        let mut buf = bridge.enc.acquire(size as usize);
        reader.read_exact(&mut buf)?;
        let seq = {
            let mut st = bridge.st.lock().unwrap();
            st.width = a;
            st.height = b;
            st.frames += 1;
            st.frames
        };
        FRAMES_IN.fetch_add(1, Ordering::Relaxed);
        bridge.enc.submit(Job {
            rgba: buf,
            w: a,
            h: b,
            seq,
        });
    }
}

/// Encodes the newest pending frame, then parks it as the raw archive
/// (`st.rgba`) that lazy catch-up re-encodes from. Buffers travel in a
/// ring — reader -> pending -> encoder -> rgba -> pool -> reader — so
/// no frame-sized copy ever happens on this path either.
fn encoder_loop(bridge: Arc<Bridge>) {
    let mut tmp: Vec<u8> = Vec::new();
    loop {
        let Job { rgba, w, h, seq } = bridge.enc.take();
        if !bridge.consumer_recent() {
            // No viewers: skip the encode but still archive the newest
            // frame so a late consumer gets an up-to-date catch-up.
            let mut st = bridge.st.lock().unwrap();
            let old = std::mem::replace(&mut st.rgba, Arc::new(rgba));
            drop(st);
            if let Ok(buf) = Arc::try_unwrap(old) {
                bridge.enc.recycle(buf);
            }
            continue;
        }
        let mut jpg = Vec::with_capacity(64 << 10);
        let t0 = Instant::now();
        encode_frame(&rgba, w, h, &mut jpg, &mut tmp);
        let ns = t0.elapsed().as_nanos() as u64;
        ENCODE_NS.fetch_add(ns, Ordering::Relaxed);
        ENCODE_LAST_NS.store(ns, Ordering::Relaxed);
        FRAMES_ENCODED.fetch_add(1, Ordering::Relaxed);
        let mut st = bridge.st.lock().unwrap();
        // A newer frame may have landed meanwhile; it will re-encode.
        if st.frames == seq {
            st.jpeg = Some(Arc::new(jpg));
            st.jpeg_seq = seq;
            bridge.cv.notify_all();
        }
        let old = std::mem::replace(&mut st.rgba, Arc::new(rgba));
        drop(st);
        if let Ok(buf) = Arc::try_unwrap(old) {
            bridge.enc.recycle(buf);
        }
    }
}

fn unpack4(b: &[u8; 16]) -> (u32, u32, u32, u32) {
    let g = |i: usize| u32::from_le_bytes(b[i * 4..i * 4 + 4].try_into().unwrap());
    (g(0), g(1), g(2), g(3))
}

// ----------------------------------------------------------- HTTP layer

struct Request {
    method: String,
    path: String,
    headers: Vec<(String, String)>, // lower-cased names
}

impl Request {
    fn header(&self, name: &str) -> Option<&str> {
        self.headers
            .iter()
            .find(|(n, _)| n == name)
            .map(|(_, v)| v.as_str())
    }

    fn wants_close(&self) -> bool {
        self.header("connection")
            .map(|v| v.eq_ignore_ascii_case("close"))
            == Some(true)
    }
}

enum HttpError {
    /// Response written, then close the connection (mirrors http.server
    /// send_error, which sets close_connection).
    Status(u16, String),
    /// Malformed request line / oversized header: just drop the connection.
    Drop,
}

fn phrase(code: u16) -> &'static str {
    match code {
        204 => "No Content",
        400 => "Bad Request",
        403 => "Forbidden",
        404 => "Not Found",
        413 => "Request Entity Too Large",
        431 => "Request Header Fields Too Large",
        501 => "Unsupported Method",
        503 => "Service Unavailable",
        _ => "Error",
    }
}

fn http_date() -> String {
    let secs = SystemTime::now()
        .duration_since(UNIX_EPOCH)
        .map(|d| d.as_secs())
        .unwrap_or(0);
    let days = (secs / 86400) as i64;
    let rem = secs % 86400;
    let (h, m, s) = (rem / 3600, rem % 3600 / 60, rem % 60);
    let wd = ((days + 4) % 7) as usize; // 1970-01-01 was a Thursday
    // Civil-from-days algorithm (Howard Hinnant).
    let z = days + 719468;
    let era = if z >= 0 { z } else { z - 146096 } / 146097;
    let doe = z - era * 146097;
    let yoe = (doe - doe / 1460 + doe / 36524 - doe / 146096) / 365;
    let y = yoe + era * 400;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let mth = if mp < 10 { mp + 3 } else { mp - 9 };
    let y = if mth <= 2 { y + 1 } else { y };
    const WD: [&str; 7] = ["Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat"];
    const MO: [&str; 12] = [
        "Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec",
    ];
    format!(
        "{}, {:02} {} {} {:02}:{:02}:{:02} GMT",
        WD[wd],
        d,
        MO[(mth - 1) as usize],
        y,
        h,
        m,
        s
    )
}

/// The explanation text http.server puts in `Error code explanation`: the Python
/// panel served its errors through it, so the rewrite keeps the same page.
fn explain(code: u16) -> &'static str {
    match code {
        400 => "Bad request syntax or unsupported method",
        403 => "Request forbidden -- authorization will not help",
        404 => "Nothing matches the given URI",
        413 => "Request entity too large",
        431 => "Request Header Fields Too Large",
        501 => "Unsupported method",
        503 => "The server cannot process the request due to a high load",
        _ => "",
    }
}

fn html_escape(s: &str) -> String {
    s.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;")
}

fn error_body(code: u16, message: &str) -> String {
    // Byte for byte the page BaseHTTPRequestHandler.error_message_format produces:
    // the frontend and any script that logs the body saw this text before.
    format!(
        "<!DOCTYPE HTML>\n<html lang=\"en\">\n    <head>\n        <meta charset=\"utf-8\">\n        \
         <title>Error response</title>\n    </head>\n    <body>\n        <h1>Error response</h1>\n\
         \x20       <p>Error code: {code}</p>\n        <p>Message: {}.</p>\n        \
         <p>Error code explanation: {code} - {}.</p>\n    </body>\n</html>\n",
        html_escape(message),
        explain(code)
    )
}

fn write_response(
    out: &mut BufWriter<&TcpStream>,
    code: u16,
    headers: &[(&str, String)],
    body: &[u8],
) -> std::io::Result<()> {
    let mut head = format!("HTTP/1.1 {} {}\r\n", code, phrase(code));
    head += &format!("Server: web-panel\r\nDate: {}\r\n", http_date());
    for (k, v) in headers {
        head += &format!("{k}: {v}\r\n");
    }
    head += &format!("Content-Length: {}\r\n\r\n", body.len());
    out.write_all(head.as_bytes())?;
    out.write_all(body)?;
    out.flush()
}

fn write_error(out: &mut BufWriter<&TcpStream>, code: u16, message: &str) -> std::io::Result<()> {
    write_response(
        out,
        code,
        // Exactly what http.server advertised for its error pages.
        &[("Content-Type", "text/html;charset=utf-8".to_string())],
        error_body(code, message).as_bytes(),
    )
}

// Same-origin gate, mirroring web-panel.py's _same_origin_ok exactly.
fn same_origin_ok(req: &Request) -> bool {
    let Some(host) = req.header("host").map(|h| h.trim()) else {
        return false;
    };
    if host.is_empty() {
        return false;
    }
    if let Some(site) = req.header("sec-fetch-site") {
        if site.trim().to_lowercase() != "same-origin" {
            return false;
        }
    }
    if let Some(origin) = req.header("origin") {
        if origin.trim().to_lowercase() == "null" || !host_matches(origin, host) {
            return false;
        }
    } else if let Some(referer) = req.header("referer") {
        if !host_matches(referer, host) {
            return false;
        }
    }
    let ctype = req
        .header("content-type")
        .unwrap_or("")
        .split(';')
        .next()
        .unwrap_or("")
        .trim()
        .to_lowercase();
    ctype == "application/json"
}

/// The netloc of `url_header` must equal `host_header` (http.server's
/// _host_matches: scheme http/https, non-empty netloc, case-insensitive).
fn host_matches(url_header: &str, host_header: &str) -> bool {
    let Some(idx) = url_header.find("://") else { return false };
    let scheme = &url_header[..idx];
    if scheme != "http" && scheme != "https" {
        return false;
    }
    let rest = &url_header[idx + 3..];
    let netloc = rest.split(['/', '?', '#']).next().unwrap_or("");
    if netloc.is_empty() {
        return false;
    }
    netloc.to_lowercase() == host_header.trim().to_lowercase()
}

enum LengthError {
    Invalid(&'static str),
    TooLarge(&'static str),
}

/// Mirrors parse_content_length: missing/invalid -> 400, huge -> 413,
/// leading zeros do not count toward the digit limit.
fn parse_content_length(value: Option<&str>) -> Result<usize, LengthError> {
    let Some(v) = value else {
        return Err(LengthError::Invalid("missing Content-Length"));
    };
    let v = v.trim();
    if v.is_empty() || !v.is_ascii() || !v.bytes().all(|c| c.is_ascii_digit()) {
        return Err(LengthError::Invalid("invalid Content-Length"));
    }
    let digits = v.trim_start_matches('0');
    let digits = if digits.is_empty() { "0" } else { digits };
    if digits.len() > MAX_CONTROL_BODY.to_string().len() {
        return Err(LengthError::TooLarge("control request body too large"));
    }
    let length: usize = digits.parse().unwrap_or(usize::MAX);
    if length > MAX_CONTROL_BODY {
        return Err(LengthError::TooLarge("control request body too large"));
    }
    Ok(length)
}

fn control_number(
    data: &Map<String, Value>,
    key: &str,
    default: f64,
    low: f64,
    high: f64,
) -> Result<f64, String> {
    let value = match data.get(key) {
        Some(v) => v,
        None => return Ok(default),
    };
    let n = match value {
        // Booleans are not numbers, exactly as in web-panel.py.
        Value::Bool(_) => return Err(format!("{key} is not a number")),
        Value::Number(n) => n,
        _ => return Err(format!("{key} is not a number")),
    };
    let Some(v) = n.as_f64() else {
        return Err(format!("{key} is not a number"));
    };
    // JSON cannot carry NaN/Infinity; the range check matches web-panel.py.
    if !v.is_finite() || !(low..=high).contains(&v) {
        return Err(format!("{key} is outside {low}..{high}"));
    }
    Ok(v)
}

fn json_response(st: &State) -> String {
    format!(
        "{{\"connected\": {}, \"power\": {}, \"width\": {}, \"height\": {}, \"frames\": {}}}",
        st.connected, st.power, st.width, st.height, st.frames
    )
}

enum Outcome {
    KeepAlive,
    Close,
}

/// One open connection, released however it ends (keep-alive, close, drop).
struct ConnGuard;

impl ConnGuard {
    fn new() -> Self {
        CONNS.fetch_add(1, Ordering::AcqRel);
        ConnGuard
    }
}

impl Drop for ConnGuard {
    fn drop(&mut self) {
        CONNS.fetch_sub(1, Ordering::AcqRel);
    }
}

/// One streaming viewer's slot in MAX_VIEWERS, released however the stream ends.
struct ViewerGuard;
impl Drop for ViewerGuard {
    fn drop(&mut self) {
        VIEWERS.fetch_sub(1, Ordering::AcqRel);
    }
}

fn enter_viewer() -> Option<ViewerGuard> {
    let mut current = VIEWERS.load(Ordering::Relaxed);
    loop {
        if current >= conf().max_viewers {
            return None;
        }
        match VIEWERS.compare_exchange_weak(
            current,
            current + 1,
            Ordering::AcqRel,
            Ordering::Relaxed,
        ) {
            Ok(_) => return Some(ViewerGuard),
            Err(now) => current = now,
        }
    }
}

fn metrics_json(bridge: &Arc<Bridge>) -> String {
    let (connected, width, height, frames) = {
        let st = bridge.st.lock().unwrap();
        (st.connected, st.width, st.height, st.frames)
    };
    let encoded = FRAMES_ENCODED.load(Ordering::Relaxed);
    let encode_ns = ENCODE_NS.load(Ordering::Relaxed);
    let encode_avg_ms = if encoded == 0 {
        0.0
    } else {
        encode_ns as f64 / encoded as f64 / 1e6
    };
    let encode_last_ms = ENCODE_LAST_NS.load(Ordering::Relaxed) as f64 / 1e6;
    // "queued" is a frame waiting in the encoder slot: 1 means the encoder is
    // behind what the kernel sends — exactly what the coalescing hides.
    let queued = bridge.enc.queued();
    format!(
        "{{\"impl\": \"rust\", \"uptime_s\": {}, \"connected\": {}, \"width\": {}, \"height\": {}, \
         \"frames\": {}, \"frames_in\": {}, \"frames_encoded\": {}, \"frames_dropped\": {}, \
         \"viewers\": {}, \"max_viewers\": {}, \"refused_viewers\": {}, \"bytes_out\": {}, \
         \"conns\": {}, \"queued\": {}, \"encode_ms_last\": {:.3}, \"encode_ms_avg\": {:.3}, \
         \"encode_count\": {}, \"write_timeouts\": {}, \"viewer_disconnects\": {}, \"write_timeout_s\": {}, \
         \"viewer_width\": {}, \"jpeg_quality\": {}}}",
        uptime().as_secs(),
        connected,
        width,
        height,
        frames,
        FRAMES_IN.load(Ordering::Relaxed),
        encoded,
        FRAMES_DROPPED.load(Ordering::Relaxed),
        VIEWERS.load(Ordering::Relaxed),
        conf().max_viewers,
        REFUSED_VIEWERS.load(Ordering::Relaxed),
        BYTES_OUT.load(Ordering::Relaxed),
        CONNS.load(Ordering::Relaxed),
        if queued { 1 } else { 0 },
        encode_last_ms,
        encode_avg_ms,
        encoded,
        WRITE_TIMEOUTS.load(Ordering::Relaxed),
        VIEWER_DISCONNECTS.load(Ordering::Relaxed),
        conf().write_timeout.as_secs(),
        conf().viewer_max_width,
        conf().jpeg_quality,
    )
}

fn handle_conn(stream: TcpStream, bridge: Arc<Bridge>) {
    let _conn = ConnGuard::new();
    let _ = stream.set_nodelay(true); // control latency: Nagle off
    let _ = stream.set_write_timeout(Some(conf().write_timeout)); // never block a thread forever
    let read_stream = match stream.try_clone() {
        Ok(s) => s,
        Err(_) => return,
    };
    let mut reader = BufReader::with_capacity(16 << 10, read_stream);
    let mut out = BufWriter::new(&stream);
    loop {
        let req = match read_request(&mut reader) {
            Ok(Some(r)) => r,
            Ok(None) => return,
            Err(HttpError::Drop) => return,
            Err(HttpError::Status(code, msg)) => {
                let _ = write_error(&mut out, code, &msg);
                return;
            }
        };
        match dispatch(&req, &bridge, &mut reader, &mut out) {
            Outcome::KeepAlive => continue,
            Outcome::Close => return,
        }
    }
}

fn read_request(reader: &mut BufReader<TcpStream>) -> Result<Option<Request>, HttpError> {
    let mut line = String::new();
    match limited_line(reader, &mut line, 64 << 10) {
        Ok(0) => return Ok(None), // clean EOF between requests
        Ok(_) => {}
        Err(_) => return Ok(None),
    }
    let line = line.trim_end();
    let mut parts = line.split(' ');
    let (Some(method), Some(path), Some(version)) = (parts.next(), parts.next(), parts.next())
    else {
        return Err(HttpError::Status(400, "Bad request syntax".into()));
    };
    if !version.starts_with("HTTP/") {
        return Err(HttpError::Status(400, "Bad request version".into()));
    }
    let mut headers = Vec::new();
    loop {
        let mut hline = String::new();
        if limited_line(reader, &mut hline, 64 << 10).is_err() {
            return Err(HttpError::Drop);
        }
        let hline = hline.trim_end();
        if hline.is_empty() {
            break;
        }
        if headers.len() >= 200 {
            return Err(HttpError::Status(431, "Too many headers".into()));
        }
        let Some((name, value)) = hline.split_once(':') else {
            return Err(HttpError::Status(400, "Bad header".into()));
        };
        headers.push((name.trim().to_lowercase(), value.trim().to_string()));
    }
    Ok(Some(Request {
        method: method.to_string(),
        path: path.to_string(),
        headers,
    }))
}

fn limited_line(
    reader: &mut BufReader<TcpStream>,
    out: &mut String,
    cap: usize,
) -> std::io::Result<usize> {
    let mut taken = reader.take(cap as u64);
    let n = taken.read_line(out)?;
    if n as usize == cap && !out.ends_with('\n') {
        return Err(std::io::Error::other("line too long"));
    }
    Ok(n)
}

fn dispatch(
    req: &Request,
    bridge: &Arc<Bridge>,
    reader: &mut BufReader<TcpStream>,
    out: &mut BufWriter<&TcpStream>,
) -> Outcome {
    if req.method == "GET" {
        return get(req, bridge, out);
    }
    if req.method != "POST" {
        let _ = write_error(out, 501, &format!("Unsupported method ('{}')", req.method));
        return Outcome::Close;
    }
    if !same_origin_ok(req) {
        let _ = write_error(out, 403, "cross-origin or non-JSON control request rejected");
        return Outcome::Close;
    }
    let length = match parse_content_length(req.header("content-length")) {
        Ok(n) => n,
        Err(LengthError::TooLarge(m)) => {
            let _ = write_error(out, 413, m);
            return Outcome::Close;
        }
        Err(LengthError::Invalid(m)) => {
            let _ = write_error(out, 400, m);
            return Outcome::Close;
        }
    };
    let mut raw = vec![0u8; length];
    if length > 0 && reader.read_exact(&mut raw).is_err() {
        return Outcome::Close;
    }
    let data = match serde_json::from_slice::<Value>(&raw) {
        Ok(v) => v,
        Err(_) => {
            // NaN/Infinity bodies land here too; web-panel.py rejected
            // those with 400 as well.
            let _ = write_error(out, 400, "control body is not JSON");
            return Outcome::Close;
        }
    };
    let data = match data {
        Value::Object(m) => m,
        _ => {
            let _ = write_error(out, 400, "control body is not a JSON object");
            return Outcome::Close;
        }
    };
    let result = match req.path.as_str() {
        "/api/touch" => control_result(|| {
            // int(control_number(...)): truncate like Python int().
            let phase = control_number(&data, "phase", 0.0, 0.0, 3.0)? as i32 as u32;
            let x = control_number(&data, "x", 0.5, 0.0, 1.0)?;
            let y = control_number(&data, "y", 0.5, 0.0, 1.0)?;
            bridge.touch(phase, x, y);
            Ok(())
        }),
        "/api/key" => {
            let name = match data.get("name") {
                Some(Value::String(s)) => Some(s.as_str()),
                _ => None,
            };
            match name {
                Some(n) if KEY_CODES.iter().any(|(k, _)| *k == n) => {
                    bridge.key(n);
                    Ok(())
                }
                _ => Err(format!("unknown key: {name:?}")),
            }
        }
        "/api/swipe" => control_result(|| {
            let x0 = control_number(&data, "x0", 0.5, 0.0, 1.0)?;
            let y0 = control_number(&data, "y0", 0.99, 0.0, 1.0)?;
            let x1 = control_number(&data, "x1", 0.5, 0.0, 1.0)?;
            let y1 = control_number(&data, "y1", 0.4, 0.0, 1.0)?;
            let duration = control_number(&data, "duration", 0.25, 0.0, 60.0)?;
            bridge.swipe(x0, y0, x1, y1, duration);
            Ok(())
        }),
        _ => {
            let _ = write_error(out, 404, "Not Found");
            return Outcome::Close;
        }
    };
    if let Err(m) = result {
        let _ = write_error(out, 400, &m);
        return Outcome::Close;
    }
    if write_response(out, 204, &[], b"").is_err() {
        return Outcome::Close;
    }
    if req.wants_close() {
        Outcome::Close
    } else {
        Outcome::KeepAlive
    }
}

fn control_result(f: impl FnOnce() -> Result<(), String>) -> Result<(), String> {
    f()
}

fn get(req: &Request, bridge: &Arc<Bridge>, out: &mut BufWriter<&TcpStream>) -> Outcome {
    match req.path.as_str() {
        "/" | "/index.html" => {
            if write_response(
                out,
                200,
                &[("Content-Type", "text/html; charset=utf-8".to_string())],
                HTML_PAGE.as_bytes(),
            )
            .is_err()
            {
                return Outcome::Close;
            }
        }
        "/api/status" => {
            let payload = {
                let st = bridge.st.lock().unwrap();
                json_response(&st)
            };
            if write_response(
                out,
                200,
                &[("Content-Type", "application/json".to_string())],
                payload.as_bytes(),
            )
            .is_err()
            {
                return Outcome::Close;
            }
        }
        "/api/metrics" => {
            let payload = metrics_json(bridge);
            if write_response(
                out,
                200,
                &[("Content-Type", "application/json".to_string())],
                payload.as_bytes(),
            )
            .is_err()
            {
                return Outcome::Close;
            }
        }
        "/frame.jpg" => {
            bridge.note_consumer();
            match ensure_fresh_jpeg(bridge) {
                Some(jpg) => {
                    if write_response(out, 200, &[("Content-Type", "image/jpeg".to_string())], &jpg)
                        .is_err()
                    {
                        return Outcome::Close;
                    }
                }
                None => {
                    let _ = write_error(out, 503, "no frame yet");
                    return Outcome::Close;
                }
            }
        }
        "/stream.mjpg" => return stream_mjpeg(bridge, out),
        _ => {
            let _ = write_error(out, 404, "Not Found");
            return Outcome::Close;
        }
    }
    if req.wants_close() {
        Outcome::Close
    } else {
        Outcome::KeepAlive
    }
}

/// The newest JPEG, re-encoded from the stored raw frame when the last
/// encode is older than the newest frame (lazy catch-up for consumers
/// attaching while the screen is static). Encoding happens outside the
/// state lock.
fn ensure_fresh_jpeg(bridge: &Arc<Bridge>) -> Option<Arc<Vec<u8>>> {
    let (seq, src, dims) = {
        let st = bridge.st.lock().unwrap();
        if st.jpeg.is_some() && st.jpeg_seq == st.frames {
            return st.jpeg.clone();
        }
        // Arc clone: no copy under the lock.
        let src = st.rgba.clone();
        let dims = (st.width, st.height);
        let seq = st.frames;
        (seq, src, dims)
    };
    let (w, h) = dims;
    if w == 0 || h == 0 || src.is_empty() {
        return None;
    }
    // One encode per frame, however many viewers ask at once: the loser of this
    // lock re-checks freshness below and takes the winner's JPEG.
    let _flight = bridge.catchup.lock().unwrap();
    {
        let st = bridge.st.lock().unwrap();
        if st.jpeg.is_some() && st.jpeg_seq == st.frames {
            return st.jpeg.clone();
        }
    }
    let mut jpg = Vec::with_capacity(64 << 10);
    let mut tmp = Vec::new();
    encode_frame(&src, w, h, &mut jpg, &mut tmp);
    let jpg = Arc::new(jpg);
    let mut st = bridge.st.lock().unwrap();
    if st.frames == seq {
        st.jpeg = Some(jpg.clone());
        st.jpeg_seq = seq;
    }
    Some(jpg)
}

fn stream_mjpeg(bridge: &Arc<Bridge>, out: &mut BufWriter<&TcpStream>) -> Outcome {
    // Refuse past MAX_VIEWERS rather than adding another thread and another
    // JPEG copy per frame; the frontend treats a 503 like any failed stream.
    let Some(_slot) = enter_viewer() else {
        let n = REFUSED_VIEWERS.fetch_add(1, Ordering::Relaxed) + 1;
        // The viewer page loads /stream.mjpg through <img src>: a 503 shows as a
        // broken image until the tab is reloaded, and the tab keeps polling
        // /api/status. So say it in the log, rate limited, not once per attempt.
        if n <= 3 || n % 100 == 0 {
            eprintln!(
                "[web-panel] refused a viewer: {} of {} slots in use ({n} refused so far)",
                VIEWERS.load(Ordering::Relaxed),
                conf().max_viewers
            );
        }
        let _ = write_error(out, 503, "too many viewers");
        return Outcome::Close;
    };
    bridge.note_consumer();
    let head = format!(
        "HTTP/1.1 200 OK\r\n\
         Server: web-panel\r\n\
         Date: {}\r\n\
         Content-Type: multipart/x-mixed-replace; boundary=frame\r\n\
         Cache-Control: no-store\r\n\
         Connection: close\r\n\
         \r\n",
        http_date()
    );
    if out.write_all(head.as_bytes()).is_err() || out.flush().is_err() {
        return Outcome::Close;
    }
    let mut last_seq: u64 = 0;
    // One buffer for every part, reused across frames: the part is written and
    // replaced 60 times a second, so its allocation must not be per frame.
    let mut part: Vec<u8> = Vec::with_capacity(96 << 10);
    loop {
        // A consumer attaching while the screen is static must not wait
        // for a frame the kernel will not send, nor see a stale one from
        // before it arrived: re-encode the stored frame when the newest
        // JPEG predates the newest frame.
        let stale = {
            let st = bridge.st.lock().unwrap();
            st.jpeg.is_none() || st.jpeg_seq != st.frames
        };
        if stale {
            let _ = ensure_fresh_jpeg(bridge);
        }
        let jpg = {
            let mut st = bridge.st.lock().unwrap();
            // Exactly like the Python loop: wait until there is a frame
            // newer than what we already sent (or the first one at all),
            // waking at least every 2 s.
            while st.frames == last_seq || st.jpeg.is_none() {
                let (guard, _) = bridge
                    .cv
                    .wait_timeout(st, Duration::from_secs(2))
                    .unwrap();
                st = guard;
            }
            last_seq = st.frames;
            st.jpeg.clone().unwrap()
        };
        bridge.note_consumer();
        part.clear();
        part.extend_from_slice(b"--frame\r\nContent-Type: image/jpeg\r\nContent-Length: ");
        part.extend_from_slice(jpg.len().to_string().as_bytes());
        part.extend_from_slice(b"\r\n\r\n");
        part.extend_from_slice(&jpg);
        part.extend_from_slice(b"\r\n");
        let failed = out.write_all(&part).and_then(|()| out.flush()).err();
        if let Some(e) = failed {
            // Two very different things end a stream here: the viewer closed its
            // side (a reload — EPIPE/ECONNRESET) or it stopped reading for the whole
            // write timeout (a suspended tab). Only the second is a resource the
            // limit has to absorb, so they are counted apart.
            if matches!(
                e.kind(),
                std::io::ErrorKind::WouldBlock | std::io::ErrorKind::TimedOut
            ) {
                let n = WRITE_TIMEOUTS.fetch_add(1, Ordering::Relaxed) + 1;
                if n <= 3 || n % 100 == 0 {
                    eprintln!(
                        "[web-panel] viewer dropped after no write completed in {:?} ({n} so far)",
                        conf().write_timeout
                    );
                }
            } else {
                VIEWER_DISCONNECTS.fetch_add(1, Ordering::Relaxed);
            }
            break;
        }
        BYTES_OUT.fetch_add(part.len() as u64, Ordering::Relaxed);
    }
    Outcome::Close
}

// ---------------------------------------------------------------- main

// ---------------------------------------------------------------- signals

#[cfg(unix)]
extern "C" {
    fn signal(signum: i32, handler: extern "C" fn(i32)) -> usize;
}

#[cfg(unix)]
extern "C" fn on_shutdown_signal(_sig: i32) {
    SHUTDOWN.store(true, Ordering::SeqCst);
}

/// SIGTERM (tini, `docker stop`) and SIGINT end the accept loop instead of
/// killing the process mid-response, so viewers get their connection closed by
/// us and the shutdown line is printed. Only the flag is touched here: a signal
/// handler may not allocate or lock.
#[cfg(unix)]
fn install_signal_handlers() {
    const SIGINT: i32 = 2;
    const SIGTERM: i32 = 15;
    unsafe {
        signal(SIGINT, on_shutdown_signal);
        signal(SIGTERM, on_shutdown_signal);
    }
}

#[cfg(not(unix))]
fn install_signal_handlers() {}

/// A limit from the environment, so a container can be tuned without a rebuild.
fn env_of<T: std::str::FromStr>(name: &str) -> Option<T> {
    match std::env::var(name) {
        Ok(v) if !v.trim().is_empty() => match v.trim().parse() {
            Ok(parsed) => Some(parsed),
            Err(_) => {
                eprintln!("[web-panel] {name}={v} is not a number: ignored");
                None
            }
        },
        _ => None,
    }
}

fn clamp<T: PartialOrd + Copy>(v: T, lo: T, hi: T) -> T {
    if v < lo {
        lo
    } else if v > hi {
        hi
    } else {
        v
    }
}

fn main() {
    let mut panel_host: Option<String> = None;
    let mut panel_port: Option<u16> = None;
    let mut listen_host: Option<String> = None;
    let mut listen_port: Option<u16> = None;
    let mut max_viewers: Option<usize> = None;
    let mut write_timeout: Option<u64> = None;
    let mut jpeg_quality: Option<i32> = None;
    let mut viewer_width: Option<u32> = None;
    let mut args = std::env::args().skip(1);
    while let Some(a) = args.next() {
        // One arm per flag: a CLI value wins over the environment, and a bad value
        // stops startup instead of silently falling back to a default.
        macro_rules! take {
            ($name:expr) => {
                match args.next() {
                    Some(v) => v,
                    None => {
                        eprintln!("[web-panel] {} needs a value", $name);
                        std::process::exit(2);
                    }
                }
            };
        }
        macro_rules! take_num {
            ($name:expr) => {
                match take!($name).parse() {
                    Ok(v) => v,
                    Err(_) => {
                        eprintln!("[web-panel] {} got a value that is not a number", $name);
                        std::process::exit(2);
                    }
                }
            };
        }
        match a.as_str() {
            "--panel-host" => panel_host = Some(take!("--panel-host")),
            "--panel-port" => panel_port = Some(take_num!("--panel-port")),
            "--listen-host" => listen_host = Some(take!("--listen-host")),
            "--listen-port" => listen_port = Some(take_num!("--listen-port")),
            "--max-viewers" => max_viewers = Some(take_num!("--max-viewers")),
            "--write-timeout" => write_timeout = Some(take_num!("--write-timeout")),
            "--jpeg-quality" => jpeg_quality = Some(take_num!("--jpeg-quality")),
            "--viewer-width" => viewer_width = Some(take_num!("--viewer-width")),
            "--help" | "-h" => {
                println!(
                    "web-panel [--panel-host H] [--panel-port N] [--listen-host H] [--listen-port N]\n\
                     \x20         [--max-viewers N] [--write-timeout SECONDS] [--jpeg-quality 1-100]\n\
                     \x20         [--viewer-width PX]\n\
                     Environment: IDROID_WEB_PANEL_MAX_VIEWERS, _WRITE_TIMEOUT, _JPEG_QUALITY,\n\
                     _VIEWER_WIDTH, and IDROID_WEB_PANEL_IMPL=rust|python|auto in the entrypoint."
                );
                return;
            }
            other => {
                eprintln!("unknown argument: {other}");
                std::process::exit(2);
            }
        }
    }

    let cfg = Config {
        panel_host: panel_host.unwrap_or_else(|| "127.0.0.1".to_string()),
        panel_port: panel_port.or(env_of("IDROID_WEB_PANEL_PORT")).unwrap_or(27042),
        listen_host: listen_host.unwrap_or_else(|| "0.0.0.0".to_string()),
        listen_port: listen_port.unwrap_or(8080),
        // Ranges, not free numbers: 0 viewers would make every stream a 503, and an
        // unbounded count is what the limit exists to prevent.
        max_viewers: clamp(
            max_viewers
                .or(env_of("IDROID_WEB_PANEL_MAX_VIEWERS"))
                .unwrap_or(8),
            1,
            64,
        ),
        write_timeout: Duration::from_secs(clamp(
            write_timeout
                .or(env_of("IDROID_WEB_PANEL_WRITE_TIMEOUT"))
                .unwrap_or(5),
            1,
            600,
        )),
        viewer_max_width: clamp(
            viewer_width
                .or(env_of("IDROID_WEB_PANEL_VIEWER_WIDTH"))
                .unwrap_or(720),
            160,
            4096,
        ),
        jpeg_quality: clamp(
            jpeg_quality
                .or(env_of("IDROID_WEB_PANEL_JPEG_QUALITY"))
                .unwrap_or(82),
            1,
            100,
        ),
    };
    println!(
        "[web-panel] limits: max_viewers={} write_timeout={:?} viewer_width={} jpeg_quality={}",
        cfg.max_viewers, cfg.write_timeout, cfg.viewer_max_width, cfg.jpeg_quality
    );
    let panel_host = cfg.panel_host.clone();
    let panel_port = cfg.panel_port;
    let listen_host = cfg.listen_host.clone();
    let listen_port = cfg.listen_port;
    let _ = CONF.set(cfg);

    let bridge = Arc::new(Bridge::new());
    {
        let bridge = bridge.clone();
        std::thread::Builder::new()
            .name("frame-encoder".into())
            .spawn(move || encoder_loop(bridge))
            .expect("spawn encoder thread");
    }
    {
        let bridge = bridge.clone();
        let host = panel_host.clone();
        std::thread::Builder::new()
            .name("panel-bridge".into())
            .spawn(move || panel_loop(bridge, host, panel_port))
            .expect("spawn panel thread");
    }

    *STARTED.lock().unwrap() = Some(Instant::now());
    install_signal_handlers();

    let listener = match TcpListener::bind((listen_host.as_str(), listen_port)) {
        Ok(l) => l,
        Err(e) => {
            eprintln!("[web-panel] cannot listen on {listen_host}:{listen_port}: {e}");
            std::process::exit(1);
        }
    };
    // Non-blocking accept so the SIGTERM flag is noticed within one poll
    // interval instead of only when the next client arrives.
    if let Err(e) = listener.set_nonblocking(true) {
        eprintln!("[web-panel] cannot set the listener non-blocking: {e}");
        std::process::exit(1);
    }
    println!("[web-panel] listening on http://{listen_host}:{listen_port}");
    while !SHUTDOWN.load(Ordering::SeqCst) {
        match listener.accept() {
            Ok((s, _)) => {
                let _ = s.set_nonblocking(false);
                let bridge = bridge.clone();
                std::thread::Builder::new()
                    .name("http-conn".into())
                    // A connection thread copies a few small buffers and one JPEG
                    // part; the default 2 MB stack is mapped per viewer and shows up
                    // as tens of MB of RSS with eight of them.
                    .stack_size(256 << 10)
                    .spawn(move || handle_conn(s, bridge))
                    .ok();
            }
            Err(ref e) if e.kind() == std::io::ErrorKind::WouldBlock => {
                std::thread::sleep(Duration::from_millis(20));
            }
            Err(e) => {
                eprintln!("[web-panel] accept: {e}");
                std::thread::sleep(Duration::from_millis(50));
            }
        }
    }
    println!(
        "[web-panel] shutting down after {:?}: {} frame(s) in, {} encoded, {} coalesced away, {} viewer(s) still attached",
        uptime(),
        FRAMES_IN.load(Ordering::Relaxed),
        FRAMES_ENCODED.load(Ordering::Relaxed),
        FRAMES_DROPPED.load(Ordering::Relaxed),
        VIEWERS.load(Ordering::Relaxed),
    );
    // Let the in-flight response of the connection being served finish: closing
    // the listener alone would leave a half-written part behind.
    std::thread::sleep(Duration::from_millis(50));
}

#[cfg(test)]
mod bench {
    use super::*;
    use std::time::Instant;

    #[test]
    fn stage_timings() {
        let (w, h) = (1170u32, 2532u32);
        let mut rgba = vec![0u8; (w * h * 4) as usize];
        for (i, b) in rgba.iter_mut().enumerate() {
            *b = (i * 7) as u8;
        }
        let mut jpg = Vec::new();
        let mut tmp = Vec::new();
        // warmup
        encode_frame(&rgba, w, h, &mut jpg, &mut tmp);
        let n = 10;
        let t0 = Instant::now();
        for _ in 0..n {
            encode_frame(&rgba, w, h, &mut jpg, &mut tmp);
        }
        println!("encode_frame total: {:?}  ({} bytes jpeg)", t0.elapsed() / n, jpg.len());

        let dw = 720usize;
        let dh = (h as f64 * 720.0 / w as f64) as usize;
        let _ = strip_and_resize(&rgba, w as usize, h as usize, dw, dh, &mut tmp);
        let t0 = Instant::now();
        for _ in 0..n {
            strip_and_resize(&rgba, w as usize, h as usize, dw, dh, &mut tmp);
        }
        println!("strip_and_resize:   {:?}", t0.elapsed() / n);
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    /// 4x4 grayscale-in-RGBA -> 2x2, hand-computed expectation for the
    /// separable triangle downscale (values truncated to u8 as the
    /// pipeline does).
    #[test]
    fn tiny_downscale() {
        let vals: [u8; 16] = [10, 20, 30, 40, 50, 60, 70, 80, 90, 100, 110, 120, 130, 140, 150, 160];
        let mut src = vec![0u8; 64];
        for (i, v) in vals.iter().enumerate() {
            src[i * 4] = *v;
            src[i * 4 + 1] = *v;
            src[i * 4 + 2] = *v;
            src[i * 4 + 3] = 255;
        }
        let mut tmp = Vec::new();
        let out = strip_and_resize(&src, 4, 4, 2, 2, &mut tmp);
        let got: Vec<u8> = out.chunks(3).map(|c| c[0]).collect();
        assert_eq!(got, vec![45, 60, 108, 123], "2x2 downscale mismatch");
    }
}


