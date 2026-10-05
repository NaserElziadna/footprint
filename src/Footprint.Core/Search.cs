using System.Runtime.CompilerServices;
using System.Threading.Channels;
using Footprint.Core.Engines;

namespace Footprint.Core;

public sealed class SearchOptions
{
    /// <summary>Engine ids to use. Empty = every engine whose <see cref="EngineInfo.DefaultEnabled"/> is set.</summary>
    public IReadOnlySet<string> Engines { get; init; } = new HashSet<string>();
    /// <summary>Categories to include. Empty = all.</summary>
    public IReadOnlySet<string> Categories { get; init; } = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
    public bool IncludeNsfw { get; init; }
}

public abstract record SearchEvent;
public sealed record SearchStarted(string Username, IReadOnlyDictionary<string, int> SitesPerEngine) : SearchEvent;
public sealed record SiteChecked(SiteResult Result) : SearchEvent;
public sealed record EngineFailed(string Engine, string Error) : SearchEvent;
public sealed record SearchCompleted(TimeSpan Elapsed, int Checks, bool Cancelled) : SearchEvent;

/// <summary>Runs every selected engine's site checks concurrently and streams the results.</summary>
public sealed class SearchRunner(EngineRegistry registry, DataStore store, FootprintSettings settings, IProber prober)
{
    public async IAsyncEnumerable<SearchEvent> RunAsync(
        string username, SearchOptions options, [EnumeratorCancellation] CancellationToken ct = default)
    {
        username = Username.Normalize(username);
        if (!Username.IsValid(username))
            throw new ArgumentException("Usernames may contain only letters, digits, '.', '_' and '-' (max 64).", nameof(username));

        var started = DateTime.UtcNow;
        var failures = new List<EngineFailed>();
        var sites = new List<SiteDefinition>();
        var perEngine = new Dictionary<string, int>();
        await registry.PrepareAsync(store, ct).ConfigureAwait(false);
        foreach (var engine in registry.Select(options.Engines))
        {
            try
            {
                var loaded = Top(Filter(await engine.LoadAsync(store, ct).ConfigureAwait(false), options), settings.MaxSitesPerEngine);
                perEngine[engine.Info.Id] = loaded.Count;
                sites.AddRange(loaded);
            }
            catch (Exception ex) when (ex is not OperationCanceledException)
            {
                failures.Add(new EngineFailed(engine.Info.Id, ex.Message));
            }
        }

        yield return new SearchStarted(username, perEngine);
        foreach (var f in failures) yield return f;

        var channel = Channel.CreateUnbounded<SiteResult>();
        var producer = Task.Run(async () =>
        {
            try
            {
                await Parallel.ForEachAsync(
                    // Interleave engines so early results come from every engine.
                    sites.Select((s, i) => (s, i)).OrderBy(x => x.i % 7).Select(x => x.s),
                    new ParallelOptions { MaxDegreeOfParallelism = Math.Max(1, settings.Concurrency), CancellationToken = ct },
                    async (site, token) => await channel.Writer.WriteAsync(await CheckAsync(site, username, token).ConfigureAwait(false), token).ConfigureAwait(false))
                    .ConfigureAwait(false);
            }
            finally
            {
                channel.Writer.TryComplete();
            }
        }, CancellationToken.None);

        var checks = 0;
        var reader = channel.Reader;
        while (true)
        {
            bool more;
            try { more = await reader.WaitToReadAsync(ct).ConfigureAwait(false); }
            catch (OperationCanceledException) { break; }
            if (!more) break;
            while (reader.TryRead(out var result))
            {
                checks++;
                yield return new SiteChecked(result);
            }
        }

        try { await producer.ConfigureAwait(false); } catch (OperationCanceledException) { }
        yield return new SearchCompleted(DateTime.UtcNow - started, checks, ct.IsCancellationRequested);
    }

    public static IEnumerable<SiteDefinition> Filter(IEnumerable<SiteDefinition> sites, SearchOptions options) =>
        sites.Where(s => (!s.Nsfw || options.IncludeNsfw) &&
                         (options.Categories.Count == 0 || options.Categories.Contains(s.Category)));

    /// <summary>Keeps the <paramref name="max"/> most popular sites (ranked first, then in database order).</summary>
    public static List<SiteDefinition> Top(IEnumerable<SiteDefinition> sites, int max)
    {
        var list = sites.ToList();
        if (max <= 0 || list.Count <= max) return list;
        return list.Select((s, i) => (s, i))
            .OrderBy(x => x.s.Rank ?? int.MaxValue).ThenBy(x => x.i)
            .Take(max).Select(x => x.s).ToList();
    }

    /// <summary>Checks one site, including the control check for hits.</summary>
    public async Task<SiteResult> CheckAsync(SiteDefinition site, string username, CancellationToken ct)
    {
        var account = site.MapUsername?.Invoke(username) ?? username;
        var result = new SiteResult
        {
            Engine = site.Engine,
            Site = site.Name,
            Url = site.ProfileUrl(account),
            Category = site.Category,
            Protection = site.Protection,
            Status = CheckStatus.Error,
        };
        if (site.AcceptsUsername is { } accepts && !accepts(account))
            return result with { Status = CheckStatus.Invalid, Detail = "username format not accepted by this site" };

        ProbeResponse response;
        try
        {
            response = await prober.SendAsync(site.BuildRequest(account), ct).ConfigureAwait(false);
        }
        catch (Exception ex) when (!ct.IsCancellationRequested)
        {
            return result with { Detail = ex is TaskCanceledException ? "timeout" : Short(ex) };
        }

        CheckStatus status;
        try { status = site.Evaluate(response, account); }
        catch (Exception ex) { return result with { HttpStatus = response.Status, Detail = "rule error: " + Short(ex) }; }
        if (status is CheckStatus.Found or CheckStatus.NotFound && BotProtection.Detect(response) is not null)
            status = CheckStatus.Unknown;
        result = result with
        {
            Status = status,
            HttpStatus = response.Status,
            ElapsedMs = response.ElapsedMs,
            Detail = status == CheckStatus.Unknown ? BotProtection.Detect(response) ?? "" : "",
        };
        if (status == CheckStatus.Found)
        {
            try { result = result with { Profile = site.ExtractProfile?.Invoke(response) ?? ProfileExtractor.FromHtml(response.Body) }; }
            catch (Exception) { /* profile extraction is best-effort */ }
        }

        if (status == CheckStatus.Found && settings.VerifyWithControl)
        {
            var control = Username.RandomControl();
            if (site.AcceptsUsername is null || site.AcceptsUsername(control))
            {
                try
                {
                    var c = await prober.SendAsync(site.BuildRequest(control), ct).ConfigureAwait(false);
                    if (site.Evaluate(c, control) == CheckStatus.Found)
                        return result with { Status = CheckStatus.Unknown, Detail = "site also reports a random username as existing" };
                }
                catch (Exception) when (!ct.IsCancellationRequested)
                {
                }
            }
        }
        return result;
    }

    private static string Short(Exception ex)
    {
        var inner = ex;
        while (inner.InnerException is not null) inner = inner.InnerException;
        var msg = inner.Message;
        return msg.Length > 80 ? msg[..80] : msg;
    }
}
