using System.Text.Json;
using System.Text.RegularExpressions;

namespace Footprint.Core.Engines;

/// <summary>
/// Socialscan (https://github.com/iojw/socialscan) asks sign-up APIs whether a username is taken, which avoids
/// profile-page guessing entirely. Ported from socialscan/platforms.py for the endpoints that need no session
/// token: GitLab (users/{u}/exists) and Reddit (api/check_username.json). Non-JSON answers (blocks) are "unknown".
/// </summary>
public sealed partial class SocialscanEngine : ISiteEngine
{
    public EngineInfo Info { get; } = new()
    {
        Id = "socialscan",
        Title = "Socialscan",
        ProjectUrl = "https://github.com/iojw/socialscan",
        License = "MPL-2.0",
        Description = "Asks sign-up APIs (GitLab, Reddit) whether the username is taken: exact answers, no page guessing.",
    };

    [GeneratedRegex(@"^(?:[a-zA-Z0-9_\.][a-zA-Z0-9_\-\.]*[a-zA-Z0-9_\-]|[a-zA-Z0-9_])$")]
    private static partial Regex GitLabName();

    private static JsonElement? Json(ProbeResponse r)
    {
        try
        {
            using var doc = JsonDocument.Parse(r.Body);
            return doc.RootElement.Clone();
        }
        catch (JsonException)
        {
            return null;
        }
    }

    internal static CheckStatus GitLab(ProbeResponse r)
    {
        if (r.Status == 401) return CheckStatus.Found;
        if (Json(r) is not { ValueKind: JsonValueKind.Object } json || !json.TryGetProperty("exists", out var exists)) return CheckStatus.Unknown;
        return exists.ValueKind == JsonValueKind.True ? CheckStatus.Found : CheckStatus.NotFound;
    }

    internal static CheckStatus Reddit(ProbeResponse r)
    {
        if (Json(r) is not { ValueKind: JsonValueKind.Object } json) return CheckStatus.Unknown;
        if (json.TryGetProperty("error", out _)) return CheckStatus.Unknown;
        if (!json.TryGetProperty("json", out var inner)) return CheckStatus.NotFound; // {} = available
        var text = inner.GetRawText().ToLowerInvariant();
        return text.Contains("already taken") || text.Contains("taken by a deleted account") ? CheckStatus.Found : CheckStatus.Invalid;
    }

    private IReadOnlyList<SiteDefinition>? _sites;

    public Task<IReadOnlyList<SiteDefinition>> LoadAsync(DataStore store, CancellationToken ct = default) =>
        Task.FromResult(_sites ??=
        [
            new SiteDefinition
            {
                Engine = Info.Id,
                Name = "GitLab",
                Category = "coding",
                AcceptsUsername = u => GitLabName().IsMatch(u),
                ProfileUrl = u => $"https://gitlab.com/{u}",
                BuildRequest = u => new ProbeRequest($"https://gitlab.com/users/{Uri.EscapeDataString(u)}/exists")
                {
                    Headers = new Dictionary<string, string> { ["X-Requested-With"] = "XMLHttpRequest", ["Accept"] = "application/json" },
                },
                Evaluate = (r, _) => GitLab(r),
            },
            new SiteDefinition
            {
                Engine = Info.Id,
                Name = "Reddit",
                Category = "social",
                ProfileUrl = u => $"https://www.reddit.com/user/{u}",
                BuildRequest = u => new ProbeRequest("https://www.reddit.com/api/check_username.json")
                {
                    Method = HttpMethod.Post,
                    Body = "user=" + Uri.EscapeDataString(u),
                    BodyContentType = "application/x-www-form-urlencoded",
                },
                Evaluate = (r, _) => Reddit(r),
            },
        ]);
}
