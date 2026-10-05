namespace Footprint.Core.Engines;

/// <summary>Describes an engine: one of the open-source tools whose checking logic Footprint reimplements.</summary>
public sealed record EngineInfo
{
    public required string Id { get; init; }
    public required string Title { get; init; }
    public required string ProjectUrl { get; init; }
    public required string License { get; init; }
    public required string Description { get; init; }
    /// <summary>Whether the engine is selected by default in a new search.</summary>
    public bool DefaultEnabled { get; init; } = true;
}

/// <summary>One site check, compiled from an engine's site database into a uniform shape.</summary>
public sealed class SiteDefinition
{
    public required string Engine { get; init; }
    public required string Name { get; init; }
    public string Category { get; init; } = "misc";
    public bool Nsfw { get; init; }
    public IReadOnlyList<string> Tags { get; init; } = [];
    public IReadOnlyList<string> Protection { get; init; } = [];
    /// <summary>Popularity rank (lower = more popular), used to pick the top sites of very large databases.</summary>
    public int? Rank { get; init; }

    /// <summary>Optional username rewrite for this site (e.g. stripping characters it does not allow).</summary>
    public Func<string, string>? MapUsername { get; init; }
    /// <summary>Optional validity check; when it fails the site reports <see cref="CheckStatus.Invalid"/>.</summary>
    public Func<string, bool>? AcceptsUsername { get; init; }

    public required Func<string, string> ProfileUrl { get; init; }
    public required Func<string, ProbeRequest> BuildRequest { get; init; }
    /// <summary>Decides the status from the response. The second argument is the (mapped) username.</summary>
    public required Func<ProbeResponse, string, CheckStatus> Evaluate { get; init; }
    public Func<ProbeResponse, IReadOnlyDictionary<string, string>>? ExtractProfile { get; init; }
}

public interface ISiteEngine
{
    EngineInfo Info { get; }

    /// <summary>Downloads (or reads from cache) the engine's site database and compiles it.</summary>
    Task<IReadOnlyList<SiteDefinition>> LoadAsync(DataStore store, CancellationToken ct = default);
}

/// <summary>Base class for engines backed by one downloadable site database.</summary>
public abstract class DatasetEngine : ISiteEngine
{
    private IReadOnlyList<SiteDefinition>? _sites;
    private readonly SemaphoreSlim _lock = new(1, 1);

    public abstract EngineInfo Info { get; }
    public abstract DataSource Source { get; }

    /// <summary>Compiles the raw database text into site definitions.</summary>
    public abstract IReadOnlyList<SiteDefinition> Parse(string json);

    public async Task<IReadOnlyList<SiteDefinition>> LoadAsync(DataStore store, CancellationToken ct = default)
    {
        if (_sites is not null) return _sites;
        await _lock.WaitAsync(ct).ConfigureAwait(false);
        try
        {
            return _sites ??= Parse(await store.GetAsync(Source, ct: ct).ConfigureAwait(false));
        }
        finally
        {
            _lock.Release();
        }
    }

    /// <summary>Drops the compiled sites so the next search re-reads the (possibly updated) database.</summary>
    public void Invalidate() => _sites = null;
}
