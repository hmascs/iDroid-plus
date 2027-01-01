// SPDX-License-Identifier: GPL-3.0-or-later
//! Takes the viewer page out of `docker/web-panel.py`, the panel that still runs as
//! the fallback, instead of keeping a second copy of the same HTML in this crate.
//!
//! The Python panel serves `HTML_PAGE` byte for byte; extracting it here means the
//! page cannot drift from the fallback, and there is exactly one copy in the tree.
//! `served_page_matches_the_python_panel` in src/main.rs checks the result again.

use std::path::PathBuf;

const MARKER: &str = "HTML_PAGE = \"\"\"";

fn main() {
    let source = PathBuf::from("../web-panel.py");
    println!("cargo:rerun-if-changed=../web-panel.py");
    println!("cargo:rerun-if-changed=build.rs");

    let text = std::fs::read_to_string(&source).unwrap_or_else(|e| {
        panic!("cannot read {} (the viewer page lives there): {e}", source.display())
    });
    let start = text.find(MARKER).unwrap_or_else(|| {
        panic!("{} no longer defines HTML_PAGE = \"\"\"", source.display())
    }) + MARKER.len();
    let end = start + text[start..].find("\"\"\"").unwrap_or_else(|| {
        panic!("HTML_PAGE in {} is not closed by \"\"\"", source.display())
    });

    let out = PathBuf::from(std::env::var("OUT_DIR").expect("OUT_DIR"));
    std::fs::write(out.join("viewer.html"), &text[start..end]).expect("write viewer.html");
}
