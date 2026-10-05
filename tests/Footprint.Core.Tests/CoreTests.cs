using Footprint.Core;
using Footprint.Core.Engines;

namespace Footprint.Core.Tests;

public class UsernameTests
{
    [Theory]
    [InlineData("john.doe_99-x", true)]
    [InlineData("", false)]
    [InlineData("a/b", false)]
    [InlineData("evil.com/?", false)]
    [InlineData("a b", false)]
    [InlineData("a#b", false)]
    [InlineData("a@b", false)]
    [InlineData("a:b", false)]
    public void Validation_blocks_url_injection(string name, bool valid) => Assert.Equal(valid, Username.IsValid(name));

    [Fact]
    public void Too_long_is_invalid() => Assert.False(Username.IsValid(new string('x', 65)));

    [Fact]
    public void Normalize_strips_at_and_spaces() => Assert.Equal("john", Username.Normalize("  @john "));

    [Fact]
    public void Random_control_is_valid() => Assert.True(Username.IsValid(Username.RandomControl()));

    [Fact]
    public void Site_keys_merge_engine_spellings()
    {
        Assert.Equal("picuki", SiteKey.For("Picuki [TikTok]"));
        Assert.Equal(SiteKey.For("GitHub"), SiteKey.For("Github"));
        Assert.NotEqual(SiteKey.For("Discord (Invite)"), SiteKey.For("Discord"));
    }

    [Fact]
    public void Variations_are_valid_and_distinct()
    {
        var v = Variations.For("john.doe");
        Assert.Contains("johndoe", v);
        Assert.Contains("john_doe", v);
        Assert.Contains("doe.john", v);
        Assert.Contains("jdoe", v);
        Assert.DoesNotContain("john.doe", v);
        Assert.All(v, x => Assert.True(Username.IsValid(x)));
        Assert.Equal(v.Count, v.Distinct(StringComparer.OrdinalIgnoreCase).Count());
    }
}

public class WhatsMyNameTests
{
    private const string Data = """
    {"categories":["social","coding","xx NSFW xx"],"sites":[
      {"name":"Alpha","uri_check":"https://alpha.test/u/{account}","e_code":200,"e_string":"profile-card","m_code":404,"m_string":"Not Found","known":["a"],"cat":"social"},
      {"name":"Beta","uri_check":"https://beta.test/api","uri_pretty":"https://beta.test/{account}","post_body":"{\"name\":\"{account}\"}",
       "headers":{"Content-Type":"application/json"},"e_code":200,"e_string":"\"id\":","m_code":200,"m_string":"null","known":["b"],"cat":"coding"},
      {"name":"Gamma","uri_check":"https://{account}.gamma.test/","strip_bad_char":".","e_code":200,"e_string":"welcome","m_code":404,"m_string":"gone","known":["c"],"cat":"social"},
      {"name":"Adult","uri_check":"https://adult.test/{account}","e_code":200,"e_string":"x","m_code":404,"m_string":"y","known":["d"],"cat":"xx NSFW xx"},
      {"name":"Retired","uri_check":"https://old.test/{account}","e_code":200,"e_string":"x","m_code":404,"m_string":"y","known":["d"],"cat":"misc","valid":false}
    ]}
    """;

    private static FakeHandler Handler() => new((req, body) => req.RequestUri!.ToString() switch
    {
        "https://alpha.test/u/johndoe" => FakeHandler.Text(200, "<div class='profile-card'>"),
        var u when u.StartsWith("https://alpha.test/u/") => FakeHandler.Text(404, "Not Found"),
        "https://beta.test/api" => FakeHandler.Text(200, body.Contains("johndoe") ? "{\"id\": 1}" : "null"),
        "https://johndoe.gamma.test/" => FakeHandler.Text(200, "welcome"),
        _ => FakeHandler.Fail(),
    });

    [Fact]
    public async Task Detects_found_post_and_stripped_usernames()
    {
        var handler = Handler();
        var r = await TestEngines.RunAsync(new WhatsMyNameEngine(), Data, "johndoe", handler);
        Assert.Equal(["Alpha", "Beta", "Gamma"], r.Keys.Order());
        Assert.All(r.Values, x => Assert.Equal(CheckStatus.Found, x.Status));
        Assert.Equal("https://beta.test/johndoe", r["Beta"].Url);
        var post = handler.Requests.First(x => x.Request.RequestUri!.Host == "beta.test");
        Assert.Equal(HttpMethod.Post, post.Request.Method);
        Assert.Equal("application/json", post.Request.Content!.Headers.ContentType!.MediaType);

        r = await TestEngines.RunAsync(new WhatsMyNameEngine(), Data, "john.doe", Handler());
        Assert.Equal(CheckStatus.Found, r["Gamma"].Status); // "." stripped
        Assert.Equal(CheckStatus.NotFound, r["Alpha"].Status);
    }

    [Fact]
    public async Task Filters_nsfw_and_categories()
    {
        var r = await TestEngines.RunAsync(new WhatsMyNameEngine(), Data, "johndoe", Handler(), options: new SearchOptions
        {
            Categories = new HashSet<string>(["coding"], StringComparer.OrdinalIgnoreCase),
        });
        Assert.Equal(["Beta"], r.Keys);
        var withNsfw = new WhatsMyNameEngine().Parse(Data);
        Assert.Equal(4, SearchRunner.Filter(withNsfw, new SearchOptions { IncludeNsfw = true }).Count());
        Assert.Equal(3, SearchRunner.Filter(withNsfw, new SearchOptions()).Count());
    }

    [Fact]
    public async Task Network_errors_are_reported_not_thrown()
    {
        var r = await TestEngines.RunAsync(new WhatsMyNameEngine(), Data, "nobody", new FakeHandler((_, _) => FakeHandler.Fail()));
        Assert.All(r.Values, x => Assert.Equal(CheckStatus.Error, x.Status));
    }
}

public class SherlockTests
{
    private const string Data = """
    {"$schema":"data.schema.json",
     "Alpha":{"errorType":"status_code","url":"https://alpha.test/u/{}","urlMain":"https://alpha.test/","username_claimed":"a"},
     "Delta":{"errorType":"message","errorMsg":["No such user"],"url":"https://delta.test/{}","urlMain":"https://delta.test/","username_claimed":"a"},
     "Epsilon":{"errorType":"status_code","regexCheck":"^[a-z]{2,5}$","url":"https://eps.test/{}","urlMain":"https://eps.test/","username_claimed":"a"},
     "Zeta":{"errorType":"status_code","url":"https://zeta.test/{}","urlProbe":"https://api.zeta.test/","request_method":"POST",
             "request_payload":{"variables":{"name":"{}"}},"urlMain":"https://zeta.test/","username_claimed":"a"},
     "Omega":{"errorType":"message","errorMsg":"nope","url":"https://omega.test/{}","urlMain":"https://omega.test/","username_claimed":"a"},
     "Codes":{"errorType":"status_code","errorCode":[200],"url":"https://codes.test/{}","urlMain":"https://codes.test/","username_claimed":"a"}}
    """;

    private static FakeHandler Handler() => new((req, body) => req.RequestUri!.ToString() switch
    {
        "https://alpha.test/u/johndoe" => FakeHandler.Text(200, "hi"),
        var u when u.StartsWith("https://alpha.test/") => FakeHandler.Text(404, ""),
        var u when u.StartsWith("https://delta.test/") => FakeHandler.Text(200, "Sorry, No such user here"),
        "https://api.zeta.test/" => FakeHandler.Text(body.Contains("\"johndoe\"") ? 200 : 404, "{}"),
        var u when u.StartsWith("https://omega.test/") => FakeHandler.Text(200, "anyone exists here"),
        var u when u.StartsWith("https://codes.test/") => FakeHandler.Text(200, ""),
        _ => FakeHandler.Fail(),
    });

    [Fact]
    public async Task Implements_sherlock_rules()
    {
        var r = await TestEngines.RunAsync(new SherlockEngine(), Data, "johndoe", Handler());
        Assert.Equal(CheckStatus.Found, r["Alpha"].Status);
        Assert.Equal(CheckStatus.NotFound, r["Delta"].Status);
        Assert.Equal(CheckStatus.Invalid, r["Epsilon"].Status);    // regexCheck rejects 7 chars
        Assert.Equal(CheckStatus.Found, r["Zeta"].Status);         // payload interpolated, probe URL used
        Assert.Equal("https://zeta.test/johndoe", r["Zeta"].Url);
        Assert.Equal(CheckStatus.NotFound, r["Codes"].Status);     // errorCode
    }

    [Fact]
    public async Task Control_check_downgrades_catch_all_sites()
    {
        var r = await TestEngines.RunAsync(new SherlockEngine(), Data, "johndoe", Handler());
        Assert.Equal(CheckStatus.Unknown, r["Omega"].Status);
        Assert.Contains("random username", r["Omega"].Detail);

        r = await TestEngines.RunAsync(new SherlockEngine(), Data, "johndoe", Handler(), control: false);
        Assert.Equal(CheckStatus.Found, r["Omega"].Status);
    }

    [Fact]
    public void Blocked_pages_are_unknown_for_message_checks()
    {
        using var doc = System.Text.Json.JsonDocument.Parse("""{"errorType":"message","errorMsg":"x"}""");
        Assert.Equal(CheckStatus.Unknown, SherlockEngine.Check(doc.RootElement, 429, "slow down"));
        Assert.Equal(CheckStatus.Unknown, SherlockEngine.Check(doc.RootElement, 202, "challenge"));
        Assert.Equal(CheckStatus.Found, SherlockEngine.Check(doc.RootElement, 200, "profile"));
    }
}

public class MergeAndReportTests
{
    private static SiteResult R(string engine, string site, CheckStatus s, Dictionary<string, string>? profile = null) =>
        new() { Engine = engine, Site = site, Url = $"https://{site.ToLowerInvariant()}.test/u", Status = s, Profile = profile ?? new() };

    [Fact]
    public void Merges_engines_and_scores_confidence()
    {
        var set = new ResultSet();
        set.Add(R("whatsmyname", "GitHub", CheckStatus.Found));
        set.Add(R("sherlock", "Github", CheckStatus.Found));
        set.Add(R("whatsmyname", "Lonely", CheckStatus.Found));
        set.Add(R("whatsmyname", "Disputed", CheckStatus.Found));
        set.Add(R("sherlock", "Disputed", CheckStatus.NotFound));
        set.Add(R("sherlock", "Nope", CheckStatus.NotFound));
        set.Add(R("maigret", "Rich", CheckStatus.Found, new() { ["fullname"] = "John" }));

        Assert.Equal(4, set.Count(CheckStatus.Found));
        var found = set.Found.ToList();
        Assert.Equal("GitHub", found[0].Site);
        Assert.Equal(2, found[0].ByEngine.Count);
        var conf = found.ToDictionary(s => s.Site, s => s.Confidence);
        Assert.True(conf["GitHub"] > conf["Lonely"]);
        Assert.True(conf["Rich"] > conf["Lonely"]);
        Assert.True(conf["Disputed"] < conf["Lonely"]);
    }

    [Fact]
    public void Exports_escape_dangerous_content()
    {
        var report = new SearchReport
        {
            Username = "john",
            Results = [R("x", "=cmd()", CheckStatus.Found), R("x", "<script>", CheckStatus.Found) with { Url = "javascript:alert(1)" }],
        };
        var csv = Reports.ToCsv(report);
        Assert.Contains("\"'=cmd()\"", csv);
        var html = Reports.ToHtml(report);
        Assert.DoesNotContain("<script>", html);
        Assert.DoesNotContain("href=\"javascript:", html);
        Assert.Contains("&lt;script&gt;", html);
        Assert.Contains("\"found\"", Reports.ToJson(report));
    }

    [Fact]
    public void History_round_trips()
    {
        var dir = Path.Combine(Path.GetTempPath(), "fp-test-" + Guid.NewGuid());
        try
        {
            var store = new HistoryStore(new FootprintSettings { DataDirectory = dir });
            var path = store.Save(new SearchReport { Username = "john", Results = [R("x", "Site", CheckStatus.Found)] });
            var list = store.List();
            Assert.Single(list);
            Assert.Equal(1, list[0].Found);
            Assert.Equal("john", list[0].Username);
            Assert.Equal(CheckStatus.Found, store.Load(path)!.Results[0].Status);
            store.Delete(Path.Combine(Path.GetTempPath(), "outside.json")); // outside the history folder: ignored
            store.Delete(path);
            Assert.Empty(store.List());
        }
        finally
        {
            if (Directory.Exists(dir)) Directory.Delete(dir, true);
        }
    }
}

public class CatalogTests
{
    [Fact]
    public void Parses_embedded_list()
    {
        var entries = Catalog.Parse(Catalog.Embedded());
        Assert.True(entries.Count > 40);
        var maigret = entries.Single(e => e.Name == "Maigret");
        Assert.Equal("Open source tools", maigret.Section);
        Assert.Equal("pip install maigret", maigret.Install);
        Assert.True(maigret.Sites > 1000);
        Assert.True(maigret.Maintained);
        Assert.False(entries.Single(e => e.Name == "nexfil").Maintained);
        Assert.DoesNotContain(entries, e => e.Summary.Contains("]("));
    }

    [Fact]
    public async Task Annotates_integrations()
    {
        var entries = await Catalog.LoadAsync(null, new EngineRegistry());
        Assert.Equal("engine:sherlock", entries.Single(e => e.Name == "Sherlock").Integration);
        Assert.Equal("dataset:whatsmyname", entries.Single(e => e.Name == "Blackbird").Integration);
        Assert.Null(entries.Single(e => e.Name == "Namechk").Integration);
        Assert.True(entries.Single(e => e.Name == "Snoop").IsExcluded);
    }
}
