using System.Text.Json;
using Footprint.Core;
using Footprint.Core.Engines;

namespace Footprint.Core.Tests;

public class EngineRuleTests
{
    private static ProbeResponse R(int status, string body = "", string? finalUrl = null, string? location = null) =>
        new(status, body, finalUrl ?? "https://example.test/john", 1) { Location = location };

    private static SiteDefinition Only(IReadOnlyList<SiteDefinition> sites, string name) => sites.Single(s => s.Name == name);

    [Fact]
    public void Maigret_merges_engine_templates_and_applies_rules()
    {
        const string data = """
        {"engines":{"Forum":{"name":"Forum","site":{"checkType":"message","url":"{urlMain}{urlSubpath}/members/?username={username}",
            "absenceStrs":["No members found"],"presenseStrs":["profile-page"],"errors":{"Too many requests":"Rate limited"}}}},
         "sites":{
          "BoardA":{"engine":"Forum","urlMain":"https://a.test","urlSubpath":"/forum","tags":["forum","gaming","us"],"alexaRank":5,"absenceStrs":["Nobody here"]},
          "Api":{"checkType":"status_code","url":"https://api.test/u/{username}","urlProbe":"https://api.test/v1/{username}","regexCheck":"^[a-z]+$","tags":["coding"]},
          "Redir":{"checkType":"response_url","url":"https://r.test/{username}","presenseStrs":["hi"]},
          "Post":{"checkType":"message","url":"https://p.test","urlProbe":"https://p.test/api","requestMethod":"POST",
                  "requestPayload":{"username":"{username}"},"headers":{"Content-Type":"application/json"},"absenceStrs":["{\"taken\":false}"]},
          "Off":{"checkType":"status_code","url":"https://off.test/{username}","disabled":true},
          "Steam":{"checkType":"status_code","url":"https://s.test/{username}","type":"steam_id"},
          "Onion":{"checkType":"status_code","url":"http://x.onion/{username}","protocol":"tor"},
          "Adult":{"checkType":"status_code","url":"https://adult.test/{username}","tags":["porn"]}}}
        """;
        var sites = new MaigretEngine().Parse(data);
        Assert.DoesNotContain(sites, s => s.Name is "Off" or "Steam" or "Onion");

        var board = Only(sites, "BoardA");
        Assert.Equal("gaming", board.Category);
        Assert.Equal(5, board.Rank);
        Assert.Equal("https://a.test/forum/members/?username=john", board.BuildRequest("john").Url);
        Assert.Equal(CheckStatus.Found, board.Evaluate(R(200, "<div class=profile-page>"), "john"));
        Assert.Equal(CheckStatus.NotFound, board.Evaluate(R(200, "profile-page No members found"), "john")); // engine list
        Assert.Equal(CheckStatus.NotFound, board.Evaluate(R(200, "profile-page Nobody here"), "john"));       // site list
        Assert.Equal(CheckStatus.Unknown, board.Evaluate(R(200, "Too many requests"), "john"));               // engine errors
        Assert.Equal(CheckStatus.Unknown, board.Evaluate(R(403, "profile-page"), "john"));

        var api = Only(sites, "Api");
        Assert.Equal("https://api.test/v1/john", api.BuildRequest("john").Url);
        Assert.Equal("https://api.test/u/john", api.ProfileUrl("john"));
        Assert.False(api.AcceptsUsername!("John1"));
        Assert.Equal(CheckStatus.Found, api.Evaluate(R(200), "john"));
        Assert.Equal(CheckStatus.NotFound, api.Evaluate(R(404), "john"));

        var redir = Only(sites, "Redir");
        Assert.False(redir.BuildRequest("john").FollowRedirects);
        Assert.Equal(CheckStatus.NotFound, redir.Evaluate(R(302), "john"));
        Assert.Equal(CheckStatus.Found, redir.Evaluate(R(200, "hi"), "john"));

        var post = Only(sites, "Post").BuildRequest("john");
        Assert.Equal(HttpMethod.Post, post.Method);
        Assert.Equal("{\"username\":\"john\"}", post.Body);

        Assert.True(Only(sites, "Adult").Nsfw);
    }

    [Fact]
    public void SocialAnalyzer_requires_every_detection()
    {
        const string data = """
        {"websites_entries":[
          {"url":"https://gh.test/{username}","detections":[{"return":"false","string":"Not the web page","type":"normal"},
            {"return":"true","string":"profile:username","type":"normal"},{"return":"true","string":"ignored","type":"advanced"}],
           "type":"Computers > Programming and Developer Software","global_rank":89,"nsfw":"false"},
          {"url":"https://masto.test/@{username}","detections":[{"type":"shared","name":"mastodon"}],"nsfw":"false"},
          {"url":"https://empty.test/{username}","detections":[],"nsfw":"false"}],
         "shared_detections":[{"name":"mastodon","detections":[{"return":"true","string":"/@{username}","type":"normal"}]}]}
        """;
        var sites = new SocialAnalyzerEngine().Parse(data);
        Assert.Equal(2, sites.Count);
        var gh = Only(sites, "gh.test");
        Assert.Equal("coding", gh.Category);
        Assert.Equal(CheckStatus.Found, gh.Evaluate(R(200, "<meta PROFILE:USERNAME>"), "john"));
        Assert.Equal(CheckStatus.Unknown, gh.Evaluate(R(200, "profile:username Not the web page"), "john")); // 50% = maybe
        Assert.Equal(CheckStatus.NotFound, gh.Evaluate(R(404, "Not the web page"), "john"));
        Assert.Equal(CheckStatus.Found, Only(sites, "masto.test").Evaluate(R(200, "href=/@john"), "john"));
    }

    [Fact]
    public void DetectDee_repairs_json_and_applies_rules()
    {
        const string data = """
        {"gitlab":{"nameCheck":"^[a-z]+$","type":"Programmer","isNSFW":false,"detect":[{"statusCode":"200","url":"https://gl.test/api?names=\%5B%s\%5D",
           "existRegex":"web_url","nonExistRegex":"\\[\\]","userPage":"https://gl.test/%s","type":"username","header":{"X-A":"1"}}]},
         "off":{"type":"Social","detect":[{"status":false,"url":"https://off.test/%s","type":"username"}]},
         "phone":{"type":"Social","detect":[{"url":"https://p.test/%s","type":"phone"}]}}
        """;
        var sites = new DetectDeeEngine().Parse(data);
        var gl = Assert.Single(sites);
        Assert.Equal("coding", gl.Category);
        Assert.Equal(@"https://gl.test/api?names=\%5Bjohn\%5D", gl.BuildRequest("john").Url);
        Assert.Equal("https://gl.test/john", gl.ProfileUrl("john"));
        Assert.Equal(CheckStatus.Found, gl.Evaluate(R(200, "[{\"web_url\":1}]"), "john"));
        Assert.Equal(CheckStatus.NotFound, gl.Evaluate(R(200, "[]"), "john"));
        Assert.Equal(CheckStatus.NotFound, gl.Evaluate(R(404, "web_url"), "john"));
    }

    [Fact]
    public void Linkook_not_match_takes_precedence()
    {
        Assert.Equal(CheckStatus.NotFound, LinkookEngine.Check(200, "missing followers", ["followers"], ["missing"]));
        Assert.Equal(CheckStatus.Found, LinkookEngine.Check(200, "hello", ["followers"], ["missing"]));
        Assert.Equal(CheckStatus.Found, LinkookEngine.Check(301, "followers", ["followers"], []));
        Assert.Equal(CheckStatus.NotFound, LinkookEngine.Check(404, "followers", ["followers"], []));
        var sites = new LinkookEngine().Parse("""{"GitHub":{"profileUrl":"https://gh.test/^USER^","queryUrl":"https://api.gh.test/users/^USER^","keyword":{"Match":["followers"]}},"Ids":{"profileUrl":"https://x.test/^USER^","isUserId":true,"keyword":{"Match":["a"]}}}""");
        var gh = Assert.Single(sites);
        Assert.Equal("https://api.gh.test/users/john", gh.BuildRequest("john").Url);
        Assert.Equal("https://gh.test/john", gh.ProfileUrl("john"));
    }

    [Fact]
    public void Nexfil_test_types()
    {
        const string data = """
        [{"url":"https://a.test/{}","test":null,"data":null},
         {"url":"https://b.test/@{}","test":"string","data":"cannot find account"},
         {"url":"https://c.test/{}","test":"redirect","data":null},
         {"url":"https://d.test/u/{}/","test":"api","data":"https://d.test/v2/users/{}/"},
         {"url":"https://e.test/{}","test":"headless","data":{"found":"x"}}]
        """;
        var sites = new NexfilEngine().Parse(data);
        Assert.Equal(4, sites.Count);
        var a = Only(sites, "a.test");
        Assert.Equal(HttpMethod.Head, a.BuildRequest("j").Method);
        Assert.Equal(CheckStatus.Found, a.Evaluate(R(405), "j"));
        Assert.Equal(CheckStatus.NotFound, a.Evaluate(R(404), "j"));
        Assert.Equal(CheckStatus.Unknown, a.Evaluate(R(403), "j"));
        var b = Only(sites, "b.test");
        Assert.Equal(CheckStatus.NotFound, b.Evaluate(R(200, "We cannot find account"), "j"));
        Assert.Equal(CheckStatus.Found, b.Evaluate(R(200, "hello"), "j"));
        var c = Only(sites, "c.test");
        Assert.Equal(CheckStatus.Found, c.Evaluate(R(200), "j"));
        Assert.Equal(CheckStatus.NotFound, c.Evaluate(R(302, location: "https://c.test/login"), "j"));
        var d = Only(sites, "d.test");
        Assert.Equal("https://d.test/v2/users/j/", d.BuildRequest("j").Url);
        Assert.Equal(CheckStatus.Found, d.Evaluate(R(200, "{\"username\":\"j\"}"), "j"));
        Assert.Equal(CheckStatus.NotFound, d.Evaluate(R(200, "{\"users\":[]}"), "j"));
    }

    [Fact]
    public void Tookie_requires_username_in_final_url()
    {
        Assert.Equal(CheckStatus.Found, TookieEngine.Check(R(200, "hi", "https://t.test/John"), "john", "none"));
        Assert.Equal(CheckStatus.NotFound, TookieEngine.Check(R(200, "hi", "https://t.test/login"), "john", "none"));
        Assert.Equal(CheckStatus.NotFound, TookieEngine.Check(R(200, "SORRY, gone", "https://t.test/john"), "john", "sorry, gone"));
        Assert.Equal(CheckStatus.NotFound, TookieEngine.Check(R(404, "", "https://t.test/john"), "john", null));
    }

    [Fact]
    public void Stalkie_scores_signals()
    {
        using var doc = JsonDocument.Parse("""
            {"name":"Reddit","url":"https://r.test/{}","errorType":"message","errorMsg":"Sorry, nobody on Reddit goes by that name.","titleContains":"u/{} -","weight":9}
            """);
        var site = doc.RootElement;
        Assert.Equal(CheckStatus.Found, StalkieEngine.Check(site, R(200, "<title>u/john - Reddit</title> john"), "john"));
        Assert.Equal(CheckStatus.NotFound, StalkieEngine.Check(site, R(200, "Sorry, nobody on Reddit goes by that name."), "john"));
        Assert.Equal(CheckStatus.NotFound, StalkieEngine.Check(site, R(200, "Sorry, nobody on Reddit goes by that&nbsp;name."), "john"));
        Assert.Equal(CheckStatus.Unknown, StalkieEngine.Check(site, R(200, "You must be logged in"), "john"));
    }

    [Fact]
    public void Enola_response_url_uses_error_url_prefix()
    {
        using var doc = JsonDocument.Parse("""{"errorType":"response_url","errorUrl":"https://e.test/404"}""");
        Assert.Equal(CheckStatus.NotFound, EnolaEngine.Check(doc.RootElement, R(200, "", "https://e.test/404?u=x")));
        Assert.Equal(CheckStatus.Found, EnolaEngine.Check(doc.RootElement, R(200, "", "https://e.test/john")));
    }

    [Fact]
    public void Url_list_rules()
    {
        var absent = new ListSite("WP", "https://{u}.wp.test", ListRule.Absent) { Markers = ["url:subdomain={u}"] };
        Assert.Equal(CheckStatus.NotFound, UrlLists.Evaluate(absent, R(200, "", "https://signup.wp.test/?subdomain=john"), "john"));
        Assert.Equal(CheckStatus.Found, UrlLists.Evaluate(absent, R(200, "", "https://john.wp.test/"), "john"));

        var present = new ListSite("PP", "https://pp.test/{u}", ListRule.Present) { Markers = ["PayPal.me/{u}"] };
        Assert.Equal(CheckStatus.Found, UrlLists.Evaluate(present, R(200, "x PayPal.me/john y"), "john"));

        var soft = new ListSite("S", "https://s.test/{u}", ListRule.Soft404);
        Assert.Equal(CheckStatus.Found, UrlLists.Evaluate(soft, R(200, "<title>John</title> profile of john"), "john"));
        Assert.Equal(CheckStatus.NotFound, UrlLists.Evaluate(soft, R(200, "john: User not found."), "john"));
        Assert.Equal(CheckStatus.NotFound, UrlLists.Evaluate(soft, R(200, "nothing"), "john"));

        var heuristic = new ListSite("H", "https://h.test/{u}", ListRule.Heuristic);
        var profilePage = "<title>john (John Doe)</title><meta property=\"og:type\" content=\"profile\"> john followers following joined";
        Assert.Equal(CheckStatus.Found, UrlLists.Evaluate(heuristic, R(200, profilePage, "https://h.test/john"), "john"));
        Assert.Equal(CheckStatus.NotFound, UrlLists.Evaluate(heuristic, R(404), "john"));
        Assert.Equal(CheckStatus.NotFound, UrlLists.Evaluate(heuristic, R(200, "<title>Page not found</title> 404", "https://h.test/"), "john"));
    }

    [Theory]
    [InlineData("userrecon", 76)]
    [InlineData("arina", 46)]
    [InlineData("nicknamefinder", 46)]
    [InlineData("gideon", 44)]
    [InlineData("netizenship", 35)]
    [InlineData("ghosttrack", 23)]
    public void Embedded_lists_are_complete(string key, int count)
    {
        var sites = UrlLists.Embedded(key);
        Assert.Equal(count, sites.Count);
        Assert.All(sites, s => Assert.Contains("{u}", s.Url));
    }

    [Fact]
    public void Python_dict_lists_parse()
    {
        var engine = DownloadedListEngine.Sagemode();
        var sites = engine.Parse("""
            sites = {
                # comment
                "GitHub": "https://github.com/{}",
                "Home": "https://example.com",
                "GitHub": "https://github.com/{}",
            }
            """);
        var gh = Assert.Single(sites);
        Assert.Equal("https://github.com/john", gh.ProfileUrl("john"));
        var s4 = DownloadedListEngine.Search4().Parse("---\nsites:\n  \"About Me\": https://about.me/{{ username }}\n  Github: https://github.com/{{ username }}   \n");
        Assert.Equal(["About Me", "Github"], s4.Select(s => s.Name));
        Assert.Equal("https://github.com/john", s4[1].BuildRequest("john").Url);
    }

    [Fact]
    public void Socialscan_parses_signup_answers()
    {
        Assert.Equal(CheckStatus.Found, SocialscanEngine.GitLab(R(200, "{\"exists\":true}")));
        Assert.Equal(CheckStatus.NotFound, SocialscanEngine.GitLab(R(200, "{\"exists\":false}")));
        Assert.Equal(CheckStatus.Unknown, SocialscanEngine.GitLab(R(200, "<html>blocked</html>")));
        Assert.Equal(CheckStatus.NotFound, SocialscanEngine.Reddit(R(200, "{}")));
        Assert.Equal(CheckStatus.Found, SocialscanEngine.Reddit(R(200, "{\"json\":{\"errors\":[[\"USERNAME_TAKEN\",\"that username is already taken\",\"user\"]]}}")));
        Assert.Equal(CheckStatus.Unknown, SocialscanEngine.Reddit(R(200, "{\"error\":429}")));
    }
}

public class CrossCuttingTests
{
    private static ProbeResponse R(int status, string body = "") => new(status, body, "https://x.test", 1);

    [Fact]
    public void Bot_protection_pages_are_detected()
    {
        Assert.NotNull(BotProtection.Detect(R(200, "<title>Just a moment...</title>")));
        Assert.NotNull(BotProtection.Detect(R(429)));
        Assert.Null(BotProtection.Detect(R(200, "<title>John</title>")));
    }

    [Fact]
    public void Profile_extractor_reads_meta_tags()
    {
        var p = ProfileExtractor.FromHtml("""
            <meta property="og:title" content="John Doe (@john)"><meta content="Builder &amp; writer" property="og:description">
            """);
        Assert.Equal("John Doe (@john)", p["name"]);
        Assert.Equal("Builder & writer", p["bio"]);
        Assert.Empty(ProfileExtractor.FromHtml("{\"json\":true}"));
    }

    [Fact]
    public void Results_merge_by_profile_host()
    {
        SiteResult Res(string engine, string site, string url) =>
            new() { Engine = engine, Site = site, Url = url, Status = CheckStatus.Found };
        var set = new ResultSet("john");
        set.Add(Res("whatsmyname", "Codewars", "https://www.codewars.com/users/john"));
        set.Add(Res("social-analyzer", "codewars.com", "https://codewars.com/users/john"));
        set.Add(Res("tookie", "john.tumblr.com", "https://john.tumblr.com/"));
        set.Add(Res("maigret", "tumblr", "https://www.tumblr.com/john"));
        Assert.Equal(2, set.Sites.Count);
        Assert.Contains(set.Sites, s => s.Site == "Codewars" && s.ByEngine.Count == 2);
        Assert.Contains(set.Sites, s => s.Key == "tumblr.com" && s.ByEngine.Count == 2);
    }

    [Fact]
    public void Top_keeps_most_popular_sites()
    {
        SiteDefinition Def(string name, int? rank) => new()
        {
            Engine = "e", Name = name, Rank = rank, ProfileUrl = u => u, BuildRequest = u => new ProbeRequest(u), Evaluate = (_, _) => CheckStatus.Found,
        };
        var top = SearchRunner.Top([Def("a", null), Def("b", 50), Def("c", 3), Def("d", null)], 3);
        Assert.Equal(["c", "b", "a"], top.Select(s => s.Name));
        Assert.Equal(4, SearchRunner.Top([Def("a", 1), Def("b", 2), Def("c", 3), Def("d", 4)], 0).Count);
    }

    [Fact]
    public void Every_open_source_tool_in_the_list_is_mapped()
    {
        var tools = Catalog.Parse(Catalog.Embedded()).Where(e => e.Section == "Open source tools").ToList();
        var registry = new EngineRegistry();
        foreach (var t in tools)
        {
            var integration = registry.IntegrationFor(t.Name);
            Assert.False(integration is null, $"{t.Name} has no integration entry");
            if (integration!.StartsWith("engine:"))
                Assert.NotNull(registry.Get(integration["engine:".Length..]));
        }
        Assert.Equal(tools.Count - 2, tools.Count(t => EngineRegistry.IsIntegrated(registry.IntegrationFor(t.Name))));
    }
}
