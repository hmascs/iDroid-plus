// SPDX-License-Identifier: GPL-3.0-or-later
import CryptoKit
import Darwin
import Foundation

// MARK: - Release and local package

extension GuestIrisinInstaller {
    static let releaseURL = URL(string: "https://api.github.com/repos/Lakr233/Irisin/releases/latest")!

    /// GitHub release CDN is slow or unreachable from mainland China. Try GitHub proxies first,
    /// keeping direct GitHub as the last candidate so a valid proxy route is preferred but not
    /// mandatory. A custom list can be supplied in bootstrap_mirror.txt (one base URL per line)
    /// or IDROID_BOOTSTRAP_MIRROR.
    static let defaultMirrorBases = [
        "https://gh-proxy.com/",
        "https://ghfast.top/",
        "https://ghproxy.net/",
        "https://github.moeyy.xyz/",
    ]

    static func mirrorBases() -> [String] {
        var bases: [String] = []
        func add(_ raw: String) {
            let value = raw.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !value.isEmpty, !value.hasPrefix("#"), !value.hasPrefix("repo "),
                  !bases.contains(value) else { return }
            bases.append(value)
        }
        if let env = ProcessInfo.processInfo.environment["IDROID_BOOTSTRAP_MIRROR"] {
            add(env)
        }
        if let text = try? String(contentsOfFile: "/private/var/idroid/bootstrap_mirror.txt", encoding: .utf8) {
            for line in text.split(whereSeparator: { $0.isNewline }) {
                add(String(line))
            }
        }
        for base in defaultMirrorBases { add(base) }
        return bases
    }

    static func mirroredURL(_ original: URL, base: String) -> URL? {
        let trimmed = base.trimmingCharacters(in: CharacterSet(charactersIn: "/"))
        guard !trimmed.isEmpty else { return nil }
        if base.contains("{url}") {
            let encoded = original.absoluteString.addingPercentEncoding(withAllowedCharacters: .urlQueryAllowed) ?? original.absoluteString
            return URL(string: base.replacingOccurrences(of: "{url}", with: encoded))
        }
        return URL(string: trimmed + "/" + original.absoluteString)
    }

    /// Optional repository URL rewrites, e.g. a line `repo <original-prefix> <mirror-prefix>`
    /// in bootstrap_mirror.txt (or IDROID_BOOTSTRAP_REPO_MIRROR="orig=mirror;..."). Irisin's
    /// default source list is applied later and derives package URLs from these sources.
    static func repoMirrorMap() -> [(from: String, to: String)] {
        var out: [(from: String, to: String)] = []
        func add(_ from: String, _ to: String) {
            let f = from.trimmingCharacters(in: .whitespacesAndNewlines)
            let t = to.trimmingCharacters(in: .whitespacesAndNewlines)
            guard !f.isEmpty, !t.isEmpty, f != t, !out.contains(where: { $0.from == f }) else { return }
            out.append((f, t))
        }
        if let env = ProcessInfo.processInfo.environment["IDROID_BOOTSTRAP_REPO_MIRROR"] {
            for pair in env.split(separator: ";") {
                let parts = pair.split(separator: "=", maxSplits: 1).map(String.init)
                if parts.count == 2 { add(parts[0], parts[1]) }
            }
        }
        if let text = try? String(contentsOfFile: "/private/var/idroid/bootstrap_mirror.txt", encoding: .utf8) {
            for rawLine in text.split(whereSeparator: { $0.isNewline }) {
                let line = rawLine.trimmingCharacters(in: .whitespacesAndNewlines)
                guard line.hasPrefix("repo ") else { continue }
                let parts = line.dropFirst("repo ".count).split(whereSeparator: { $0 == " " || $0 == "\t" })
                if parts.count >= 2 { add(String(parts[0]), String(parts[1])) }
            }
        }
        return out
    }

    static func rewriteRepositorySource(_ source: String) -> String {
        var out = source
        for pair in repoMirrorMap() where out.contains(pair.from) {
            out = out.replacingOccurrences(of: pair.from, with: pair.to)
        }
        return out
    }

    static func candidateURLs(for original: URL) -> [URL] {
        var out: [URL] = []
        for base in mirrorBases() {
            if let url = mirroredURL(original, base: base), !out.contains(url) {
                out.append(url)
            }
        }
        if !out.contains(original) { out.append(original) }
        return out
    }

    struct Asset {
        let tag: String
        let version: String
        let name: String
        let url: URL
        let digest: String
    }

    static func copyLocalPackage(_ path: String, to destination: URL) throws {
        let prefix = "/var/root/Library/Caches/vphoned-irisin-"
        guard path.hasPrefix(prefix), path.hasSuffix(".deb"),
              let id = UUID(uuidString: String(path.dropFirst(prefix.count).dropLast(4))),
              path == prefix + id.uuidString + ".deb"
        else { throw GuestAPIError.invalidRequest("Invalid staged Irisin package path") }

        let descriptor = open(path, O_RDONLY | O_NOFOLLOW)
        guard descriptor >= 0 else {
            throw GuestAPIError.operationFailed("Could not open staged Irisin package")
        }
        defer { close(descriptor) }
        var info = stat()
        guard fstat(descriptor, &info) == 0,
              info.st_mode & mode_t(S_IFMT) == mode_t(S_IFREG),
              info.st_size > 0, info.st_size <= 64 * 1024 * 1024
        else { throw GuestAPIError.invalidRequest("Irisin package must be a regular file under 64 MiB") }
        let data = try FileHandle(fileDescriptor: descriptor, closeOnDealloc: false).readToEnd() ?? Data()
        guard data.count == info.st_size else {
            throw GuestAPIError.operationFailed("Could not read the complete Irisin package")
        }
        try data.write(to: destination, options: .atomic)
        try? FileManager.default.removeItem(atPath: path)
    }

    static func releaseAsset(architecture: String) throws -> Asset {
        let data = try fetchReleaseData()
        guard let json = try JSONSerialization.jsonObject(with: data) as? [String: Any],
              let tag = json["tag_name"] as? String,
              tag.range(of: "^v[0-9]+(\\.[0-9]+){2,3}$", options: .regularExpression) != nil,
              let assets = json["assets"] as? [[String: Any]]
        else { throw GuestAPIError.operationFailed("GitHub did not return a valid Irisin release") }
        let version = String(tag.dropFirst())
        let name = "wiki.qaq.irisin_\(version)_\(architecture).deb"
        guard let asset = assets.first(where: { $0["name"] as? String == name }),
              let address = asset["browser_download_url"] as? String,
              let url = URL(string: address), url.scheme == "https", url.host == "github.com",
              url.path == "/Lakr233/Irisin/releases/download/\(tag)/\(name)",
              let rawDigest = asset["digest"] as? String,
              rawDigest.range(of: "^sha256:[0-9a-f]{64}$", options: .regularExpression) != nil
        else { throw GuestAPIError.operationFailed("The latest Irisin release has no verified \(architecture) package") }
        return Asset(tag: tag, version: version, name: name, url: url,
                     digest: String(rawDigest.dropFirst("sha256:".count)))
    }
}

// MARK: - HTTPS

extension GuestIrisinInstaller {
    private static func fetchReleaseData() throws -> Data {
        var lastError: Error = URLError(.unknown)
        for url in candidateURLs(for: releaseURL) {
            do {
                let data = try fetchOnce(url, reportDownload: false, requestTimeout: 20, resourceTimeout: 30)
                guard let json = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
                      json["tag_name"] is String, json["assets"] is [[String: Any]]
                else {
                    lastError = GuestAPIError.operationFailed("Mirror did not return a GitHub release response: \(url.host ?? "unknown")")
                    continue
                }
                return data
            } catch {
                lastError = error
            }
        }
        throw lastError
    }

    static func fetchVerifiedPackage(_ url: URL, digest: String, reportDownload: Bool) throws -> Data {
        var lastError: Error = URLError(.unknown)
        for candidate in candidateURLs(for: url) {
            if reportDownload {
                updatePackageProgress(detail: "Downloading Irisin from \(candidate.host ?? "mirror")… ", progressPermille: nil)
            }
            do {
                let data = try fetchOnce(candidate, reportDownload: reportDownload)
                let got = SHA256.hash(data: data).map { String(format: "%02x", $0) }.joined()
                if got == digest { return data }
                lastError = GuestAPIError.operationFailed("The download from \(candidate.host ?? "mirror") did not match its checksum")
            } catch {
                lastError = error
            }
        }
        throw lastError
    }

    private final class HTTPResult: @unchecked Sendable {
        let semaphore = DispatchSemaphore(value: 0)
        var value: Result<(Data, URLResponse), Error>?

        func finish(data: Data?, response: URLResponse?, error: Error?) {
            if let error {
                value = .failure(error)
            } else if let data, let response {
                value = .success((data, response))
            } else {
                value = .failure(GuestAPIError.operationFailed("Empty Irisin download response"))
            }
            semaphore.signal()
        }
    }

    /// How many times a request that got no answer is tried. GitHub's release CDN is slow or
    /// unreachable from some networks, and a second try may find a better route.
    private static let downloadAttempts = 3

    static func fetch(_ url: URL, reportDownload: Bool = false) throws -> Data {
        var lastError: Error = URLError(.unknown)
        for attempt in 1 ... downloadAttempts {
            if attempt > 1 {
                if reportDownload {
                    updatePackageProgress(detail: "Download attempt \(attempt) of \(downloadAttempts)…", progressPermille: nil)
                }
                // A moment for a busy or failing route to settle before asking again.
                Thread.sleep(forTimeInterval: attempt == 2 ? 3 : 8)
            }
            do {
                return try fetchOnce(url, reportDownload: reportDownload)
            } catch let error as GuestAPIError {
                // GitHub answered: a refusal or a wrong package is not made right by asking again.
                throw error
            } catch {
                lastError = error
            }
        }
        throw lastError
    }

    private static func fetchOnce(_ url: URL, reportDownload: Bool,
                                  requestTimeout: TimeInterval = 90,
                                  resourceTimeout: TimeInterval = 300) throws -> Data {
        let configuration = URLSessionConfiguration.ephemeral
        // A slow route to the CDN may take longer than half a minute to answer, and a package
        // of a few megabytes longer than three minutes to arrive: wait for it, then try again.
        configuration.timeoutIntervalForRequest = requestTimeout
        configuration.timeoutIntervalForResource = resourceTimeout
        // A guest that has just booted may not have a route yet.
        configuration.waitsForConnectivity = true
        let session = URLSession(configuration: configuration)
        defer { session.invalidateAndCancel() }
        var request = URLRequest(url: url)
        request.setValue("application/vnd.github+json", forHTTPHeaderField: "Accept")
        request.setValue("vphoned-Irisin-installer", forHTTPHeaderField: "User-Agent")
        let result = HTTPResult()
        let task = session.dataTask(with: request) { data, response, error in
            result.finish(data: data, response: response, error: error)
        }
        task.resume()
        let deadline = Date().addingTimeInterval(resourceTimeout + 10)
        while result.semaphore.wait(timeout: .now() + 0.2) != .success {
            if reportDownload {
                downloadProgress(received: task.countOfBytesReceived,
                                 total: task.countOfBytesExpectedToReceive)
            }
            if Date() >= deadline {
                task.cancel()
                // Timed out, not refused: the next attempt may still get through.
                throw URLError(.timedOut)
            }
        }
        if reportDownload {
            downloadProgress(received: task.countOfBytesReceived,
                             total: task.countOfBytesExpectedToReceive)
        }
        let (data, response) = try result.value!.get()
        guard let http = response as? HTTPURLResponse, http.statusCode == 200 else {
            throw GuestAPIError.operationFailed("Irisin download returned HTTP \((response as? HTTPURLResponse)?.statusCode ?? 0)")
        }
        guard data.count <= 64 * 1024 * 1024 else {
            throw GuestAPIError.operationFailed("Irisin download exceeds 64 MiB")
        }
        return data
    }
}
