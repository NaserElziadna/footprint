using Footprint.Core;
using Footprint.Core.Engines;

var settings = FootprintSettings.Load();
var registry = new EngineRegistry();
var store = new DataStore(settings);

if (args.Length == 0 || args[0] is "-h" or "--help" or "help")
{
    PrintHelp();
    return 0;
}

try
{
    return args[0] switch
    {
        "search" => await Search(args[1..]),
        "engines" => await ListEngines(),
        "update" => await Update(),
        "catalog" => await ShowCatalog(),
        "variations" when args.Length > 1 => PrintVariations(args[1]),
        _ => Fail($"Unknown command: {args[0]}"),
    };
}
catch (ArgumentException ex)
{
    return Fail(ex.Message);
}

async Task<int> Search(string[] a)
{
    string? username = null, output = null;
    var engines = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
    var categories = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
    bool nsfw = false, all = false;
    for (var i = 0; i < a.Length; i++)
    {
        switch (a[i])
        {
            case "--engines": foreach (var e in a[++i].Split(',', StringSplitOptions.RemoveEmptyEntries)) engines.Add(e); break;
            case "--categories": foreach (var c in a[++i].Split(',', StringSplitOptions.RemoveEmptyEntries)) categories.Add(c); break;
            case "--nsfw": nsfw = true; break;
            case "--all": all = true; break;
            case "--no-control": settings.VerifyWithControl = false; break;
            case "--concurrency": settings.Concurrency = int.Parse(a[++i]); break;
            case "-o" or "--output": output = a[++i]; break;
            default:
                if (a[i].StartsWith('-')) return Fail($"Unknown option {a[i]}");
                username = a[i];
                break;
        }
    }
    if (username is null) return Fail("Usage: footprint search <username> [options]");
    foreach (var e in engines)
        if (registry.Get(e) is null) return Fail($"Unknown engine '{e}'. Run 'footprint engines'.");

    using var cts = new CancellationTokenSource();
    Console.CancelKeyPress += (_, ev) => { ev.Cancel = true; cts.Cancel(); };
    using var prober = new HttpProber(settings);
    var runner = new SearchRunner(registry, store, settings, prober);
    var options = new SearchOptions { Engines = engines, Categories = categories, IncludeNsfw = nsfw };
    var results = new List<SiteResult>();
    var started = DateTime.UtcNow;
    double elapsed = 0;

    await foreach (var ev in runner.RunAsync(username, options, cts.Token))
    {
        switch (ev)
        {
            case SearchStarted s:
                Console.Error.WriteLine($"Checking @{s.Username} on {s.SitesPerEngine.Values.Sum()} sites ({string.Join(", ", s.SitesPerEngine.Select(kv => $"{kv.Key} {kv.Value}"))})");
                break;
            case EngineFailed f:
                Console.Error.WriteLine($"! {f.Engine}: {f.Error}");
                break;
            case SiteChecked { Result: var r }:
                results.Add(r);
                if (all || r.Status == CheckStatus.Found)
                    Console.WriteLine($"[{r.Status.ToString().ToLowerInvariant(),9}] {r.Site,-30} {r.Url}  ({r.Engine})");
                break;
            case SearchCompleted c:
                elapsed = c.Elapsed.TotalSeconds;
                Console.Error.WriteLine($"{(c.Cancelled ? "Stopped" : "Done")} in {elapsed:0.0}s, {c.Checks} checks");
                break;
        }
    }

    var report = new SearchReport
    {
        Username = Username.Normalize(username),
        StartedUtc = started,
        ElapsedSeconds = elapsed,
        Engines = results.Select(r => r.Engine).Distinct().ToList(),
        Results = results,
    };
    var set = report.ToResultSet();
    Console.Error.WriteLine($"{set.Count(CheckStatus.Found)} unique sites with an account named '{report.Username}'");
    if (output is not null)
    {
        var text = Path.GetExtension(output).ToLowerInvariant() switch
        {
            ".csv" => Reports.ToCsv(report),
            ".html" or ".htm" => Reports.ToHtml(report),
            _ => Reports.ToJson(report),
        };
        await File.WriteAllTextAsync(output, text);
        Console.Error.WriteLine($"Report written to {output}");
    }
    return 0;
}

async Task<int> ListEngines()
{
    foreach (var e in registry.Engines)
    {
        string status;
        try { status = $"{(await e.LoadAsync(store)).Count} sites"; }
        catch (Exception ex) { status = "unavailable: " + ex.Message; }
        Console.WriteLine($"{e.Info.Id,-16} {e.Info.Title,-18} {status,-14} {(e.Info.DefaultEnabled ? "" : "(opt-in) ")}{e.Info.ProjectUrl}");
    }
    return 0;
}

async Task<int> Update()
{
    foreach (var e in registry.Engines.OfType<DatasetEngine>())
    {
        await store.GetAsync(e.Source, force: true);
        e.Invalidate();
        Console.WriteLine($"{e.Info.Id,-16} -> {store.PathFor(e.Source)}");
    }
    await store.GetAsync(Catalog.Source, force: true);
    Console.WriteLine($"{"catalog",-16} -> {store.PathFor(Catalog.Source)}");
    return 0;
}

async Task<int> ShowCatalog()
{
    foreach (var group in (await Catalog.LoadAsync(store, registry)).GroupBy(e => e.Section))
    {
        Console.WriteLine($"\n## {group.Key}");
        foreach (var e in group)
            Console.WriteLine($"  {e.Name,-22} {(e.Sites?.ToString() ?? ""),6}  {(e.Integration ?? (e.Maintained ? "" : "unmaintained")),-26} {e.Url}");
    }
    return 0;
}

int PrintVariations(string username)
{
    foreach (var v in Variations.For(username)) Console.WriteLine(v);
    return 0;
}

static int Fail(string message)
{
    Console.Error.WriteLine(message);
    return 1;
}

static void PrintHelp() => Console.WriteLine("""
    footprint: username search across the web, powered by open-source namechecker databases.

    Commands:
      search <username> [--engines a,b] [--categories social,coding] [--nsfw] [--all]
                        [--no-control] [--concurrency N] [-o report.(json|csv|html)]
      engines           list engines and how many sites each checks
      update            re-download every site database
      catalog           show the osint-namecheckers-list catalog and what Footprint integrates
      variations <name> suggest alternative spellings of a username
    """);
