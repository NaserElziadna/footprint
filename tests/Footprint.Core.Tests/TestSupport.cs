using System.Net;
using System.Text;
using Footprint.Core;
using Footprint.Core.Engines;

namespace Footprint.Core.Tests;

/// <summary>An HTTP handler answering from a function, so tests never touch the network.</summary>
public sealed class FakeHandler(Func<HttpRequestMessage, string, HttpResponseMessage> respond) : HttpMessageHandler
{
    public List<(HttpRequestMessage Request, string Body)> Requests { get; } = [];

    protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken ct)
    {
        var body = request.Content is null ? "" : await request.Content.ReadAsStringAsync(ct);
        lock (Requests) Requests.Add((request, body));
        var resp = respond(request, body);
        resp.RequestMessage ??= request;
        return resp;
    }

    public static HttpResponseMessage Text(int status, string text) =>
        new((HttpStatusCode)status) { Content = new StringContent(text, Encoding.UTF8, "text/html") };

    public static HttpResponseMessage Fail() => throw new HttpRequestException("unreachable");
}

public static class TestEngines
{
    public static async Task<Dictionary<string, SiteResult>> RunAsync(
        DatasetEngine engine, string json, string username, FakeHandler handler, bool control = true, SearchOptions? options = null)
    {
        var settings = new FootprintSettings { VerifyWithControl = control, Concurrency = 4, DataDirectory = Path.GetTempPath() };
        var registry = new EngineRegistry([new StaticEngine(engine, json)]);
        using var prober = new HttpProber(handler);
        var runner = new SearchRunner(registry, new DataStore(settings), settings, prober);
        var results = new Dictionary<string, SiteResult>();
        await foreach (var ev in runner.RunAsync(username, options ?? new SearchOptions()))
            if (ev is SiteChecked c) results[c.Result.Site] = c.Result;
        return results;
    }

    /// <summary>Wraps a dataset engine so it parses inline JSON instead of downloading.</summary>
    private sealed class StaticEngine(DatasetEngine inner, string json) : ISiteEngine
    {
        public EngineInfo Info => inner.Info;
        public Task<IReadOnlyList<SiteDefinition>> LoadAsync(DataStore store, CancellationToken ct = default) =>
            Task.FromResult(inner.Parse(json));
    }
}
