using System.Diagnostics;
using System.Net;
using System.Text;

namespace Footprint.Core;

public sealed record ProbeRequest(string Url)
{
    public HttpMethod Method { get; init; } = HttpMethod.Get;
    public IReadOnlyDictionary<string, string>? Headers { get; init; }
    public string? Body { get; init; }
    public string BodyContentType { get; init; } = "application/json";
    public bool FollowRedirects { get; init; }
}

public sealed record ProbeResponse(int Status, string Body, string FinalUrl, long ElapsedMs)
{
    public string? Location { get; init; }
}

public interface IProber
{
    Task<ProbeResponse> SendAsync(ProbeRequest request, CancellationToken ct);
}

/// <summary>Performs site checks over HTTP. Thread-safe; share one instance per search.</summary>
public sealed class HttpProber : IProber, IDisposable
{
    public const int MaxBodyBytes = 2 * 1024 * 1024;

    private readonly HttpClient _direct;
    private readonly HttpClient _redirecting;

    public HttpProber(FootprintSettings settings)
    {
        _direct = Create(settings, followRedirects: false);
        _redirecting = Create(settings, followRedirects: true);
    }

    /// <summary>For tests: route every request through the given handler.</summary>
    public HttpProber(HttpMessageHandler handler)
    {
        _direct = new HttpClient(handler, disposeHandler: false);
        _redirecting = _direct;
    }

    private static HttpClient Create(FootprintSettings s, bool followRedirects)
    {
        var handler = new SocketsHttpHandler
        {
            AllowAutoRedirect = followRedirects,
            MaxAutomaticRedirections = 10,
            AutomaticDecompression = DecompressionMethods.All,
            MaxConnectionsPerServer = 8,
            PooledConnectionLifetime = TimeSpan.FromMinutes(2),
            UseCookies = false,
        };
        if (!string.IsNullOrWhiteSpace(s.Proxy))
        {
            handler.Proxy = new WebProxy(s.Proxy);
            handler.UseProxy = true;
        }
        var client = new HttpClient(handler) { Timeout = TimeSpan.FromSeconds(s.TimeoutSeconds) };
        client.DefaultRequestHeaders.TryAddWithoutValidation("User-Agent", s.UserAgent);
        client.DefaultRequestHeaders.TryAddWithoutValidation("Accept", "text/html,application/xhtml+xml,application/json;q=0.9,*/*;q=0.8");
        client.DefaultRequestHeaders.TryAddWithoutValidation("Accept-Language", "en-US,en;q=0.9");
        return client;
    }

    public async Task<ProbeResponse> SendAsync(ProbeRequest request, CancellationToken ct)
    {
        using var msg = new HttpRequestMessage(request.Method, request.Url);
        if (request.Body is not null)
        {
            msg.Content = new StringContent(request.Body, Encoding.UTF8);
            msg.Content.Headers.Remove("Content-Type");
            msg.Content.Headers.TryAddWithoutValidation("Content-Type", request.BodyContentType);
        }
        if (request.Headers is not null)
        {
            foreach (var (key, value) in request.Headers)
            {
                if (key.StartsWith("Content-", StringComparison.OrdinalIgnoreCase))
                {
                    // Content headers belong on the body; ignore them for body-less requests.
                    if (msg.Content is null) continue;
                    msg.Content.Headers.Remove(key);
                    msg.Content.Headers.TryAddWithoutValidation(key, value);
                }
                else
                {
                    msg.Headers.Remove(key);
                    msg.Headers.TryAddWithoutValidation(key, value);
                }
            }
        }

        var client = request.FollowRedirects ? _redirecting : _direct;
        var sw = Stopwatch.StartNew();
        using var resp = await client.SendAsync(msg, HttpCompletionOption.ResponseHeadersRead, ct).ConfigureAwait(false);
        var body = await ReadLimitedAsync(resp, ct).ConfigureAwait(false);
        return new ProbeResponse(
            (int)resp.StatusCode,
            body,
            resp.RequestMessage?.RequestUri?.ToString() ?? request.Url,
            sw.ElapsedMilliseconds)
        {
            Location = resp.Headers.Location?.ToString(),
        };
    }

    private static async Task<string> ReadLimitedAsync(HttpResponseMessage resp, CancellationToken ct)
    {
        await using var stream = await resp.Content.ReadAsStreamAsync(ct).ConfigureAwait(false);
        var buffer = new byte[MaxBodyBytes];
        var total = 0;
        int read;
        while (total < buffer.Length && (read = await stream.ReadAsync(buffer.AsMemory(total), ct).ConfigureAwait(false)) > 0)
            total += read;
        Encoding encoding;
        try
        {
            var charset = resp.Content.Headers.ContentType?.CharSet?.Trim('"');
            encoding = string.IsNullOrEmpty(charset) ? Encoding.UTF8 : Encoding.GetEncoding(charset);
        }
        catch (ArgumentException)
        {
            encoding = Encoding.UTF8;
        }
        return encoding.GetString(buffer, 0, total);
    }

    public void Dispose()
    {
        _direct.Dispose();
        if (!ReferenceEquals(_direct, _redirecting)) _redirecting.Dispose();
    }
}
