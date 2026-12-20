# In-app log MCP

Version 1302 and later starts a read-only MCP server from `MainActivity`
on `127.0.0.1:8765/mcp`.  The server lives inside the APK and reads the
current guest logs directly; it does not require a log ZIP export.

## Tools

- `list_logs` — list the allowlisted logs, size, mtime and path.
- `read_log(entry, grep?, tail_lines?, max_chars?)` — read one log, with
  optional Java-regex filtering and a line/character bound.

The entry list follows `LogShare.GUEST_LOGS`.  ADI, APNs, accounts,
signature requests, credentials, and the GSA body are not exposed.
The server never writes files, runs commands, controls the screen, or
injects text.

The listener is loopback-only.  It shuts down when the iDroid activity is
destroyed; if the Android process is killed, reopen iDroid.

## 1310 login-diagnostic coverage

The 1305 diagnostic build keeps the same MCP reader and these probes in
`store_console.log` so one login click leaves the whole trail:

- `+[AMSAuthenticationViewServiceLauncher launchWithClientInfo:action:xpcEndpoint:]`
  (the wrong instance-only hook was the reason the 1302 log had no AMSUI line);
- all of the store sign-in UI services are injected and logged:
  `StoreKitUIService`, `AMSUIAuthenticationViewService`, `AuthKitUIService`,
  `AppleIDSetupUIService`, `AAUIViewService`, `GameCenterUIService`;
- every AMS request in the store processes logs method, host, path (no query)
  and HTTP/error result; direct `NSURLSession` completions do too;
- XPC service names from App Store/UI processes are logged;
- selector censuses for `AMSAuthenticationViewServiceLauncher`,
  `AMSAuthenticationViewService`, `AMSUIAuthenticationViewService` and
  `StoreKitUIService` are written once.
- every store process, including `storekitd`, is now verbose and tees into
  `store_console.log` (1304 only teed selected processes; an AMSUI launch from
  `storekitd` was invisible);
- the auth header trace includes whether `X-MMe-Nas-Qualify` and
  `X-MMe-Nas-E` are present.
- `idroid-anisetted` now launches the bundled loopback SAP signer
  `idroid-sapd` (`127.0.0.1:8099`); its log is exposed as `sapd`.

1307 briefly added manual NAC/NQ signing to the App Store
`auth.itunes.apple.com` request.  The reference project does not use NQ for
App Store login (its NAC bridge is restricted to iCloud), so 1308 reverts
that change and keeps the SAP signer only.

1309 makes sapd fetch Apple's SAP setup certificate over HTTP/1.0, so the
CDN's chunked HTTP/1.1 response no longer makes signer setup fail.

1310 logs which `UIViewController` is presented and puts `viewWillAppear:`
traces only on `AAUISignInController` and `AKTapToSignInViewController`;
it does not hook every UIViewController lifecycle method.

The 1303 build also wrapped `UIViewController` lifecycle/presentation and
`NSURLSession` completions.  That combination crashed App Store on open
(`SIGSEGV` while loading the Today page); 1304 removes those two wrappers and
keeps only request-start logging plus the AMSUI/store-UI probes.

The probes log names, URLs and status values only; request bodies, query
strings, cookies, passwords/tokens and ADI material are not logged.

## DSH client

The DSH profile bundle `@local/idroid-log-mcp` uses the Streamable HTTP
transport at `http://127.0.0.1:8765/mcp`.  It is a client only; the MCP
server is in this APK.
