# Bundled `idroid-sapd`

`idroid-sapd` is the prebuilt `sapd-ios` from the public
`alpersamur3/asoft-hosted` project (OneiOS's Rust port of ipatool's SAP
engine).  It listens only on `127.0.0.1:8099` and signs App Store
`X-Apple-ActionSignature` requests through the existing iDroid
`storehooks` bridge (`SSVFairPlaySAPSession`, `AMSMescal*`).

- Upstream source: <https://github.com/alpersamur3/asoft-hosted/tree/main/sapd>
- Used binary: `oneios/sapd/sapd-ios` from the
  `hosted27-gpu-addon-24A446-c9436ae8` add-on
  (`hosted27-gpu-addon-24A446.bin`, SHA-256
  `c9436ae8ab4dcc9c5f4df39738e4551a08da051a46422a7b0c09b39d7f5f4b51`).
- `idroid-sapd` SHA-256:
  `f920ae556f36dfe382a920d611c90bca2a0ee443d83846d5fae89243ef42c057`.
- Local patch: the outgoing SAP request line in `src/httpc.rs` was changed from
  `HTTP/1.1` to `HTTP/1.0` (and the same string was binary-patched in the
  prebuilt executable, then re-signed).  Apple's CDN now answers the SAP
  setup certificate with `Transfer-Encoding: chunked` on HTTP/1.1, which
  sapd's minimal HTTP reader rejects; HTTP/1.0 gets `Connection: close` and
  a body that the reader accepts.
- Licence: GPL-2.0 (Unicorn 2.1.4 is linked into the binary).  The source
  used to build it, including the Unicorn patch and build scripts, is in
  this directory.  Apple's `CoreFP`, `CommerceKit`, `CommerceCore` and
  `CoreFP.icxs` are not in this repository; the service downloads them
  from Apple's CDN into its `SAPD_HOME` at first use and verifies their
  pinned hashes.

`idroid-anisetted` launches `/usr/libexec/idroid-sapd` with
`SAPD_HOME=/private/var/idroid/sapd/state` at boot.  Its log is
`/private/var/tmp/idroid-sapd.log` and is exposed read-only by the bundled
log MCP as `sapd`.
