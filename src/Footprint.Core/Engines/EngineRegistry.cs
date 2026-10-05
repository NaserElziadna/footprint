using Footprint.Core.Engines;

namespace Footprint.Core;

/// <summary>All engines Footprint knows about, plus how each tool in the namecheckers list maps onto them.</summary>
public sealed class EngineRegistry
{
    private readonly CategoryIndex _categories = new();

    public EngineRegistry()
    {
        var wmn = new WhatsMyNameEngine();
        _categories.Attach(wmn);
        Engines =
        [
            // On by default: maintained databases with precise per-site rules.
            wmn,
            new SherlockEngine(_categories.Lookup),
            new MaigretEngine(),
            new SocialAnalyzerEngine(),
            new DetectDeeEngine(),
            new LinkookEngine(),
            new TookieEngine(),
            new StalkieEngine(),
            new SocialscanEngine(),
            // Opt-in: older snapshots and tools with one generic rule for every site.
            new EnolaEngine(),
            new NexfilEngine(),
            DownloadedListEngine.AliensEye(),
            DownloadedListEngine.Sagemode(),
            DownloadedListEngine.Thorndyke(),
            DownloadedListEngine.Search4(),
            Hardcoded("userrecon", "Userrecon", "https://github.com/wishihab/userrecon", "MIT",
                "76 sites from the userrecon.sh bash script (not-found phrases and 404s)."),
            Hardcoded("arina", "Arina-OSINT", "https://github.com/AlexC-ux/Arina-OSINT", "MIT",
                "46 checks (strong on Russian services) ported from its checker registry."),
            Hardcoded("nicknamefinder", "NicknameFinder", "https://github.com/restanse/NicknameFinder", "MIT",
                "46 sites in social, video, games, forums and payments; found on HTTP 200."),
            Hardcoded("gideon", "Gideon", "https://github.com/YouVBeenHacked/gideon", "MIT",
                "44 sites from Gideon's nickname module; found on HTTP 200."),
            Hardcoded("netizenship", "netizenship", "https://github.com/rahulrajpl/netizenship", "MIT",
                "35 sites; found on a successful response, with a few page-text exceptions."),
            Hardcoded("ghosttrack", "GhostTrack", "https://github.com/HunxByts/GhostTrack", "MIT",
                "23 major platforms from GhostTrack's username tracker; found on HTTP 200."),
        ];
    }

    public EngineRegistry(IEnumerable<ISiteEngine> engines) => Engines = engines.ToList();

    private static HardcodedListEngine Hardcoded(string id, string title, string url, string license, string description) =>
        new(new EngineInfo { Id = id, Title = title, ProjectUrl = url, License = license, Description = description, DefaultEnabled = false }, id);

    public IReadOnlyList<ISiteEngine> Engines { get; }

    public ISiteEngine? Get(string id) => Engines.FirstOrDefault(e => e.Info.Id.Equals(id, StringComparison.OrdinalIgnoreCase));

    public IEnumerable<ISiteEngine> Select(IReadOnlySet<string> ids) =>
        ids.Count == 0 ? Engines.Where(e => e.Info.DefaultEnabled) : Engines.Where(e => ids.Contains(e.Info.Id));

    /// <summary>Makes sure site categories are available before other engines borrow them.</summary>
    public Task PrepareAsync(DataStore store, CancellationToken ct) => _categories.EnsureAsync(store, ct);

    /// <summary>
    /// Maps the tools from osint-namecheckers-list (by name) to the engine that reimplements them.
    /// Tools that only reuse another tool's site database map to that engine.
    /// </summary>
    public static readonly IReadOnlyDictionary<string, string> ToolIntegrations = new Dictionary<string, string>(StringComparer.OrdinalIgnoreCase)
    {
        ["Maigret"] = "engine:maigret",
        ["Sherlock"] = "engine:sherlock",
        ["Enola"] = "engine:enola",
        ["Snoop"] = "not integrated: its database license forbids use without the author's consent",
        ["Aliens Eye"] = "engine:aliens-eye",
        ["Blackbird"] = "dataset:whatsmyname",
        ["WhatsMyName"] = "engine:whatsmyname",
        ["Naminter"] = "dataset:whatsmyname",
        ["Linkook"] = "engine:linkook",
        ["social-analyzer"] = "engine:social-analyzer",
        ["nexfil"] = "engine:nexfil",
        ["DetectDee"] = "engine:detectdee",
        ["vesper"] = "dataset:sherlock",
        ["tookie-osint"] = "engine:tookie",
        ["Investigo"] = "dataset:sherlock",
        ["sagemode"] = "engine:sagemode",
        ["username_searcher"] = "dataset:social-analyzer",
        ["Arina-OSINT"] = "engine:arina",
        ["GhostTrack"] = "engine:ghosttrack",
        ["Userrecon"] = "engine:userrecon",
        ["NicknameFinder"] = "engine:nicknamefinder",
        ["netizenship"] = "engine:netizenship",
        ["Search4"] = "engine:search4",
        ["Stalkie"] = "engine:stalkie",
        ["Socialscan"] = "engine:socialscan",
        ["recon-ng"] = "dataset:whatsmyname",
        ["SocialPath"] = "not integrated: needs personal API keys for its few platforms",
        ["thorndyke"] = "engine:thorndyke",
        ["sherlock-go"] = "dataset:sherlock",
        ["Gideon"] = "engine:gideon",
    };

    /// <summary>True when the integration string means Footprint actually runs the tool's checks or data.</summary>
    public static bool IsIntegrated(string? integration) =>
        integration is not null && !integration.StartsWith("not integrated", StringComparison.Ordinal);

    public string? IntegrationFor(string toolName) => ToolIntegrations.GetValueOrDefault(toolName);

    /// <summary>Builds a site-key -> category index from WhatsMyName so engines without categories can use it.</summary>
    private sealed class CategoryIndex
    {
        private WhatsMyNameEngine? _source;
        private Dictionary<string, string> _map = new();

        public void Attach(WhatsMyNameEngine source) => _source = source;

        public string? Lookup(string key) => _map.GetValueOrDefault(key);

        public async Task EnsureAsync(DataStore store, CancellationToken ct)
        {
            if (_map.Count > 0 || _source is null) return;
            try
            {
                var sites = await _source.LoadAsync(store, ct).ConfigureAwait(false);
                var map = new Dictionary<string, string>();
                foreach (var s in sites) map.TryAdd(SiteKey.For(s.Name), s.Category);
                _map = map;
            }
            catch (InvalidOperationException)
            {
                // No category data offline; engines fall back to "misc".
            }
        }
    }
}
