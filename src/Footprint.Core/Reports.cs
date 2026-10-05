using System.Net;
using System.Text;
using System.Text.Json;

namespace Footprint.Core;

/// <summary>A finished (or stopped) search, as saved to history and exported.</summary>
public sealed record SearchReport
{
    public required string Username { get; init; }
    public DateTime StartedUtc { get; init; } = DateTime.UtcNow;
    public double ElapsedSeconds { get; init; }
    public IReadOnlyList<string> Engines { get; init; } = [];
    public IReadOnlyList<SiteResult> Results { get; init; } = [];

    public ResultSet ToResultSet()
    {
        var set = new ResultSet(Username);
        foreach (var r in Results) set.Add(r);
        return set;
    }
}

public static class Reports
{
    private const string ReportCss = """
        :root{--bg:#fff;--fg:#1c1d1f;--mu:#6b6f76;--bd:#e3e3df;--ok:#2b8a3e;--okb:#e6f4ea;--ac:#3b5bdb}
        @media (prefers-color-scheme:dark){:root{--bg:#131416;--fg:#e8e8e6;--mu:#9a9ea6;--bd:#2d2f33;--ok:#69db7c;--okb:#1d2f22;--ac:#748ffc}}
        body{margin:0;background:var(--bg);color:var(--fg);font:15px/1.5 "Segoe UI",system-ui,sans-serif}
        main{max-width:960px;margin:0 auto;padding:24px 16px}h1{margin:0 0 4px}a{color:var(--ac)}
        .mu{color:var(--mu)}table{width:100%;border-collapse:collapse;margin-top:16px}
        th,td{text-align:left;padding:8px;border-bottom:1px solid var(--bd);vertical-align:top}
        th{font-size:12px;text-transform:uppercase;color:var(--mu)}td.u{word-break:break-all}
        .b{display:inline-block;font-size:12px;border-radius:99px;padding:0 8px;background:var(--okb);color:var(--ok);margin:1px}
        .p{font-size:13px;color:var(--mu)}
        """;

    public static string ToJson(SearchReport report)
    {
        var set = report.ToResultSet();
        var found = set.Found.Select(s => new
        {
            site = s.Site,
            url = s.Url,
            category = s.Category,
            confidence = s.Confidence,
            engines = s.ByEngine.Where(kv => kv.Value.Status == CheckStatus.Found).Select(kv => kv.Key),
            profile = s.Profile,
        });
        return JsonSerializer.Serialize(new { report.Username, report.StartedUtc, report.ElapsedSeconds, report.Engines, found, results = report.Results }, Json.Options);
    }

    public static string ToCsv(SearchReport report)
    {
        static string Esc(string? v)
        {
            v ??= "";
            if (v.Length > 0 && "=+-@\t\r".Contains(v[0])) v = "'" + v; // spreadsheet formula injection
            return "\"" + v.Replace("\"", "\"\"") + "\"";
        }
        var sb = new StringBuilder("site,url,category,status,confidence,engines\n");
        foreach (var s in report.ToResultSet().Sites.OrderBy(s => s.Status).ThenByDescending(s => s.Confidence).ThenBy(s => s.Site))
        {
            var engines = string.Join(" ", s.ByEngine.Select(kv => $"{kv.Key}:{kv.Value.Status.ToString().ToLowerInvariant()}"));
            sb.AppendJoin(',', Esc(s.Site), Esc(s.Url), Esc(s.Category), Esc(s.Status.ToString()), s.Confidence, Esc(engines)).Append('\n');
        }
        return sb.ToString();
    }

    /// <summary>A self-contained, printable HTML report of the found accounts.</summary>
    public static string ToHtml(SearchReport report)
    {
        static string H(string? s) => WebUtility.HtmlEncode(s ?? "");
        static string SafeHref(string url) =>
            Uri.TryCreate(url, UriKind.Absolute, out var u) && (u.Scheme == "https" || u.Scheme == "http") ? H(u.ToString()) : "#";

        var set = report.ToResultSet();
        var sb = new StringBuilder();
        sb.Append("<!doctype html><html lang=\"en\"><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\">")
          .Append($"<title>Footprint report: {H(report.Username)}</title><style>{ReportCss}</style></head><body><main>")
          .Append($"<h1>@{H(report.Username)}</h1>")
          .Append($"<div class=\"mu\">{set.Count(CheckStatus.Found)} accounts found · {set.Sites.Count} sites checked · ")
          .Append($"{report.StartedUtc.ToLocalTime():yyyy-MM-dd HH:mm} · engines: {H(string.Join(", ", report.Engines))}</div>")
          .Append("<table><thead><tr><th>Site</th><th>Profile</th><th>Category</th><th>Confidence</th><th>Engines</th></tr></thead><tbody>\n");
        foreach (var s in set.Found)
        {
            var profile = string.Join(" · ", s.Profile.Take(6).Select(kv => $"<b>{H(kv.Key)}</b> {H(kv.Value)}"));
            var engines = string.Concat(s.ByEngine.Where(kv => kv.Value.Status == CheckStatus.Found).Select(kv => $"<span class=\"b\">{H(kv.Key)}</span>"));
            sb.Append($"<tr><td>{H(s.Site)}</td><td class=\"u\"><a href=\"{SafeHref(s.Url)}\" rel=\"noopener noreferrer\">{H(s.Url)}</a>")
              .Append(profile.Length > 0 ? $"<div class=\"p\">{profile}</div>" : "")
              .Append($"</td><td>{H(s.Category)}</td><td>{s.Confidence}%</td><td>{engines}</td></tr>\n");
        }
        sb.Append("""
            </tbody></table>
            <p class="mu">Generated by Footprint. A "found" result means the site's response matched the account-exists pattern; it does not prove identity.</p>
            </main></body></html>
            """);
        return sb.ToString();
    }
}

/// <summary>Saves searches as JSON files under the data directory.</summary>
public sealed class HistoryStore(FootprintSettings settings)
{
    private string Dir => Path.Combine(settings.DataDirectory, "history");

    public sealed record Entry(string Path, string Username, DateTime StartedUtc, int Found)
    {
        public DateTime StartedLocal => StartedUtc.ToLocalTime();
    }

    public string Save(SearchReport report)
    {
        Directory.CreateDirectory(Dir);
        var found = report.ToResultSet().Count(CheckStatus.Found);
        // The summary lives in the file name so listing history never has to parse the reports.
        var path = Path.Combine(Dir, $"{report.StartedUtc:yyyyMMdd-HHmmss}_{found}_{report.Username}.json");
        File.WriteAllText(path, JsonSerializer.Serialize(report, Json.Options));
        return path;
    }

    public static Entry? Describe(string path)
    {
        var parts = Path.GetFileNameWithoutExtension(path).Split('_', 3);
        if (parts.Length != 3 || !int.TryParse(parts[1], out var found) ||
            !DateTime.TryParseExact(parts[0], "yyyyMMdd-HHmmss", null,
                System.Globalization.DateTimeStyles.AssumeUniversal | System.Globalization.DateTimeStyles.AdjustToUniversal, out var when))
            return null;
        return new Entry(path, parts[2], when, found);
    }

    public IReadOnlyList<Entry> List()
    {
        if (!Directory.Exists(Dir)) return [];
        var list = new List<Entry>();
        foreach (var file in Directory.EnumerateFiles(Dir, "*.json"))
            if (Describe(file) is { } entry) list.Add(entry);
        return list.OrderByDescending(e => e.StartedUtc).ToList();
    }

    public SearchReport? Load(string path)
    {
        try { return JsonSerializer.Deserialize<SearchReport>(File.ReadAllText(path), Json.Options); }
        catch (Exception ex) when (ex is IOException or JsonException) { return null; }
    }

    public void Delete(string path)
    {
        // Only delete files inside the history directory.
        var full = Path.GetFullPath(path);
        if (full.StartsWith(Path.GetFullPath(Dir) + Path.DirectorySeparatorChar, StringComparison.Ordinal) && File.Exists(full))
            File.Delete(full);
    }
}
