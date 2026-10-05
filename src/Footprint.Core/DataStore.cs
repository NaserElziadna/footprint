namespace Footprint.Core;

/// <summary>A downloadable upstream file (site database, README, ...).</summary>
public sealed record DataSource(string Id, string Url, string FileName)
{
    /// <summary>Optional fix-up applied before validating JSON (e.g. DetectDee's invalid escapes).</summary>
    public Func<string, string>? Repair { get; init; }
}

/// <summary>Downloads upstream site databases and caches them on disk.</summary>
public sealed class DataStore
{
    private readonly FootprintSettings _settings;
    private readonly HttpClient _http;

    public DataStore(FootprintSettings settings, HttpClient? http = null)
    {
        _settings = settings;
        _http = http ?? CreateClient(settings);
    }

    public string CacheDirectory => Path.Combine(_settings.DataDirectory, "datasets");

    public string PathFor(DataSource source) => Path.Combine(CacheDirectory, source.FileName);

    public DateTime? LastUpdated(DataSource source)
    {
        var path = PathFor(source);
        return File.Exists(path) ? File.GetLastWriteTimeUtc(path) : null;
    }

    /// <summary>
    /// Returns the file's text, downloading it when missing, stale or <paramref name="force"/> is set.
    /// If a download fails but an older copy exists, the old copy is used.
    /// </summary>
    public async Task<string> GetAsync(DataSource source, bool force = false, CancellationToken ct = default)
    {
        var path = PathFor(source);
        var fresh = File.Exists(path) &&
                    DateTime.UtcNow - File.GetLastWriteTimeUtc(path) < TimeSpan.FromHours(_settings.DataMaxAgeHours);
        if (fresh && !force) return await File.ReadAllTextAsync(path, ct).ConfigureAwait(false);

        try
        {
            var text = await _http.GetStringAsync(source.Url, ct).ConfigureAwait(false);
            if (source.FileName.EndsWith(".json", StringComparison.OrdinalIgnoreCase))
                using (System.Text.Json.JsonDocument.Parse(source.Repair?.Invoke(text) ?? text)) { } // never cache a broken file
            Directory.CreateDirectory(CacheDirectory);
            var tmp = path + ".tmp";
            await File.WriteAllTextAsync(tmp, text, ct).ConfigureAwait(false);
            File.Move(tmp, path, overwrite: true);
            return text;
        }
        catch (Exception ex) when (ex is HttpRequestException or TaskCanceledException or System.Text.Json.JsonException)
        {
            if (ct.IsCancellationRequested) throw;
            if (File.Exists(path)) return await File.ReadAllTextAsync(path, ct).ConfigureAwait(false);
            throw new InvalidOperationException($"Could not download {source.Id} from {source.Url}: {ex.Message}", ex);
        }
    }

    private static HttpClient CreateClient(FootprintSettings settings)
    {
        var handler = new HttpClientHandler();
        if (!string.IsNullOrWhiteSpace(settings.Proxy))
        {
            handler.Proxy = new System.Net.WebProxy(settings.Proxy);
            handler.UseProxy = true;
        }
        var client = new HttpClient(handler) { Timeout = TimeSpan.FromSeconds(60) };
        client.DefaultRequestHeaders.UserAgent.ParseAdd("Footprint/0.2 (+https://github.com/NaserElziadna/footprint)");
        return client;
    }
}
