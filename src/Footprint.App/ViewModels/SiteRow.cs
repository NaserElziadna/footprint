using CommunityToolkit.Mvvm.ComponentModel;
using Footprint.Core;

namespace Footprint.App.ViewModels;

public sealed record EngineBadge(string Engine, CheckStatus Status, string Text, string Tooltip);

/// <summary>One site in the results list (all engines' results for it, merged).</summary>
public sealed partial class SiteRow : ObservableObject
{
    public SiteRow(MergedSite site)
    {
        Model = site;
        Recompute();
    }

    public MergedSite Model { get; }

    public string Site => Model.Site;
    public string Url => Model.Url;
    public string Category => Model.Category;
    public CheckStatus Status { get; private set; }
    public int Confidence { get; private set; }
    public string ConfidenceText => Status == CheckStatus.Found ? $"{Confidence}%" : "";
    public bool HasProfile => Model.Profile.Count > 0;
    public string ProfileText => string.Join("   ", Model.Profile.Take(8).Select(kv => $"{kv.Key}: {kv.Value}"));
    public string? Protection =>
        Model.ByEngine.Values.SelectMany(r => r.Protection).Distinct().ToList() is { Count: > 0 } p ? "protected: " + string.Join(", ", p) : null;

    public IReadOnlyList<EngineBadge> Badges =>
        Model.ByEngine.Values.Select(r => new EngineBadge(
            r.Engine,
            r.Status,
            r.HttpStatus is { } code ? $"{r.Engine} · {code}" : r.Engine,
            $"{r.Engine}: {r.Status}{(string.IsNullOrEmpty(r.Detail) ? "" : " (" + r.Detail + ")")}")).ToList();

    /// <summary>Raises change notifications after the merged site received another engine's result.</summary>
    public void Refresh()
    {
        Recompute();
        OnPropertyChanged(string.Empty);
    }

    private void Recompute()
    {
        Status = Model.Status;
        Confidence = Model.Confidence;
    }
}
