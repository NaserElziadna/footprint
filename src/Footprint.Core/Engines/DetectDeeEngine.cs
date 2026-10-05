using System.Text.Json;
using System.Text.RegularExpressions;

namespace Footprint.Core.Engines;

/// <summary>
/// DetectDee (https://github.com/piaolin/DetectDee). Ported from cmd/detect.go: the first "username" detect
/// entry decides; found when the status matches statusCode (if set), existRegex matches (if set) and
/// nonExistRegex does not. A body means POST. Redirects are followed. Placeholder is %s.
/// </summary>
public sealed partial class DetectDeeEngine : DatasetEngine
{
    public override EngineInfo Info { get; } = new()
    {
        Id = "detectdee",
        Title = "DetectDee",
        ProjectUrl = "https://github.com/piaolin/DetectDee",
        License = "MIT",
        Description = "~380 sites (social, security, developer) with status and regex rules.",
    };

    public override DataSource Source { get; } = new(
        "detectdee",
        "https://raw.githubusercontent.com/piaolin/DetectDee/HEAD/data.json",
        "detectdee-data.json")
    {
        Repair = Repair,
    };

    // data.json contains escapes such as "\%" that strict JSON parsers reject; double those backslashes.
    [GeneratedRegex(@"\\([""\\/bfnrtu])|\\(.)")]
    private static partial Regex Escapes();

    internal static string Repair(string json) =>
        Escapes().Replace(json, m => m.Groups[1].Success ? m.Value : @"\\" + m.Groups[2].Value);

    private static Regex? Compile(string? pattern)
    {
        if (string.IsNullOrEmpty(pattern)) return null;
        try { return new Regex(pattern, RegexOptions.None, TimeSpan.FromMilliseconds(200)); }
        catch (ArgumentException) { return null; }
    }

    private static string Fill(string s, string u) => s.Contains("%s") ? s.Replace("%s", u) : s;

    public override IReadOnlyList<SiteDefinition> Parse(string json)
    {
        using var doc = JsonDocument.Parse(Repair(json));
        var list = new List<SiteDefinition>();
        foreach (var prop in doc.RootElement.EnumerateObject())
        {
            var site = prop.Value;
            if (!site.TryGetProperty("detect", out var detects) || detects.ValueKind != JsonValueKind.Array) continue;
            var detect = detects.EnumerateArray().FirstOrDefault();
            if (detect.ValueKind != JsonValueKind.Object) continue;
            if (detect.TryGetProperty("status", out var st) && st.ValueKind == JsonValueKind.False) continue;  // disabled
            if (!(detect.Str("type") ?? "").Contains("username") || detect.Str("search") is not null) continue;
            var url = detect.Str("url");
            if (url is null) continue;
            var userPage = detect.Str("userPage") ?? url;
            var statusCode = detect.Str("statusCode");
            var exist = Compile(detect.Str("existRegex"));
            var nonExist = Compile(detect.Str("nonExistRegex"));
            var nameCheck = Compile(site.Str("nameCheck"));
            var body = detect.Str("body");
            var headers = detect.StrDict("header") ?? detect.StrDict("headers");
            var type = (site.Str("type") ?? "misc").ToLowerInvariant();
            var nsfw = site.Bool("isNSFW");
            list.Add(new SiteDefinition
            {
                Engine = Info.Id,
                Name = prop.Name,
                Category = nsfw ? "nsfw" : type switch
                {
                    "social" or "socail" => "social",
                    "programmer" => "coding",
                    "cybersecurity" => "tech",
                    _ => type,
                },
                Nsfw = nsfw,
                AcceptsUsername = nameCheck is null ? null : u => nameCheck.IsMatch(u),
                ProfileUrl = u => Fill(userPage, u),
                BuildRequest = u => new ProbeRequest(Fill(url, u))
                {
                    Method = body is null ? HttpMethod.Get : HttpMethod.Post,
                    Body = body is null ? null : Fill(body, u),
                    BodyContentType = headers?.GetValueOrDefault("Content-Type") ?? "application/x-www-form-urlencoded",
                    Headers = headers,
                    FollowRedirects = true,
                },
                Evaluate = (r, _) =>
                {
                    var statusOk = statusCode is null || r.Status.ToString() == statusCode;
                    var existOk = exist is null || exist.IsMatch(r.Body);
                    var missing = nonExist is not null && nonExist.IsMatch(r.Body);
                    return statusOk && existOk && !missing ? CheckStatus.Found : CheckStatus.NotFound;
                },
            });
        }
        return list;
    }
}
