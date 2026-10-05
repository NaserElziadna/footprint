using System.Collections.ObjectModel;
using System.ComponentModel;
using System.IO;
using System.Windows;
using System.Windows.Data;
using System.Windows.Threading;
using CommunityToolkit.Mvvm.ComponentModel;
using CommunityToolkit.Mvvm.Input;
using Footprint.Core;
using Microsoft.Win32;

namespace Footprint.App.ViewModels;

public sealed partial class SearchViewModel : ObservableObject
{
    private readonly AppServices _services;
    private readonly Dictionary<string, SiteRow> _rows = new();
    private readonly DispatcherTimer _refreshTimer;
    private ResultSet _results = new();
    private CancellationTokenSource? _cts;
    private Dictionary<string, int> _totals = new();
    private int _checks;
    private bool _dirty;
    private SearchReport? _lastReport;

    public SearchViewModel(AppServices services)
    {
        _services = services;
        foreach (var e in services.Registry.Engines)
            (e.Info.DefaultEnabled ? Engines : ExtraEngines)
                .Add(new Toggle(e.Info.Id, e.Info.Title, e.Info.DefaultEnabled) { Tooltip = e.Info.Description });

        // Live shaping re-sorts/re-filters only the rows that changed, instead of resetting the whole list.
        var view = (ListCollectionView)CollectionViewSource.GetDefaultView(Rows);
        view.Filter = o => o is SiteRow r && Matches(r);
        view.CustomSort = new SiteRowComparer();
        view.IsLiveSorting = true;
        view.IsLiveFiltering = true;
        foreach (var p in new[] { nameof(SiteRow.Status), nameof(SiteRow.Confidence), nameof(SiteRow.Site) })
        {
            view.LiveSortingProperties.Add(p);
            view.LiveFilteringProperties.Add(p);
        }
        RowsView = view;
        _refreshTimer = new DispatcherTimer(DispatcherPriority.Background) { Interval = TimeSpan.FromMilliseconds(300) };
        _refreshTimer.Tick += (_, _) => FlushUpdates();
    }

    public event Action<SearchReport>? SearchFinished;

    /// <summary>Engines with precise per-site rules (selected by default).</summary>
    public ObservableCollection<Toggle> Engines { get; } = [];
    /// <summary>Opt-in engines: older snapshots and tools with one generic rule for every site.</summary>
    public ObservableCollection<Toggle> ExtraEngines { get; } = [];

    private IEnumerable<Toggle> AllEngines => Engines.Concat(ExtraEngines);

    public ObservableCollection<Toggle> Categories { get; } = [];
    public ObservableCollection<SiteRow> Rows { get; } = [];
    public ObservableCollection<string> Suggestions { get; } = [];
    public ICollectionView RowsView { get; }

    [ObservableProperty, NotifyCanExecuteChangedFor(nameof(SearchCommand))] private string _username = "";
    [ObservableProperty, NotifyCanExecuteChangedFor(nameof(SearchCommand)), NotifyCanExecuteChangedFor(nameof(StopCommand))]
    private bool _isRunning;
    [ObservableProperty] private bool _includeNsfw;
    [ObservableProperty] private bool _hasResults;
    [ObservableProperty] private double _progress;
    [ObservableProperty] private string _statusText = "Enter a username and press Search.";
    [ObservableProperty] private CheckStatus _filter = CheckStatus.Found;
    [ObservableProperty] private string _filterText = "";
    [ObservableProperty] private int _foundCount;
    [ObservableProperty] private int _unknownCount;
    [ObservableProperty] private int _notFoundCount;
    [ObservableProperty] private int _errorCount;
    [ObservableProperty] private string _categorySummary = "all";

    partial void OnFilterChanged(CheckStatus value) => RowsView.Refresh();
    partial void OnFilterTextChanged(string value) => RowsView.Refresh();
    partial void OnUsernameChanged(string value) => UpdateSuggestions();

    public async Task InitializeAsync()
    {
        try
        {
            // Parsing the databases (Maigret's is 2.5 MB) happens off the UI thread.
            await Task.Run(() => _services.Registry.PrepareAsync(_services.Store, CancellationToken.None));
            var cats = new SortedSet<string>(StringComparer.OrdinalIgnoreCase);
            foreach (var engine in _services.Registry.Engines)
            {
                try
                {
                    foreach (var s in await Task.Run(() => engine.LoadAsync(_services.Store)))
                        if (!s.Nsfw && !string.IsNullOrEmpty(s.Category)) cats.Add(s.Category);
                }
                catch (Exception ex)
                {
                    var toggle = AllEngines.FirstOrDefault(t => t.Id == engine.Info.Id);
                    if (toggle is not null) { toggle.IsEnabled = false; toggle.IsSelected = false; toggle.Tooltip = ex.Message; }
                }
            }
            foreach (var c in cats)
            {
                var t = new Toggle(c, c);
                t.PropertyChanged += (_, _) => UpdateCategorySummary();
                Categories.Add(t);
            }
        }
        catch (Exception ex)
        {
            StatusText = "Could not load site databases: " + ex.Message;
        }
    }

    private void UpdateCategorySummary()
    {
        var selected = Categories.Where(c => c.IsSelected).Select(c => c.Label).ToList();
        CategorySummary = selected.Count == 0 ? "all" : string.Join(", ", selected);
    }

    private void UpdateSuggestions()
    {
        Suggestions.Clear();
        var name = Footprint.Core.Username.Normalize(Username ?? "");
        if (Footprint.Core.Username.IsValid(name))
            foreach (var v in Variations.For(name, 12)) Suggestions.Add(v);
    }

    private bool Matches(SiteRow r)
    {
        if (r.Status != Filter) return false;
        return string.IsNullOrWhiteSpace(FilterText) ||
               r.Site.Contains(FilterText, StringComparison.OrdinalIgnoreCase) ||
               r.Category.Contains(FilterText, StringComparison.OrdinalIgnoreCase) ||
               r.Url.Contains(FilterText, StringComparison.OrdinalIgnoreCase);
    }

    private bool CanSearch() => !IsRunning && !string.IsNullOrWhiteSpace(Username);

    [RelayCommand(CanExecute = nameof(CanSearch))]
    private async Task SearchAsync()
    {
        var username = Footprint.Core.Username.Normalize(Username);
        if (!Footprint.Core.Username.IsValid(username))
        {
            StatusText = "Usernames may contain only letters, digits, '.', '_' and '-' (max 64 characters).";
            return;
        }
        var engines = AllEngines.Where(e => e.IsSelected && e.IsEnabled).Select(e => e.Id).ToHashSet();
        if (engines.Count == 0)
        {
            StatusText = "Select at least one engine.";
            return;
        }

        Reset(username);
        IsRunning = true;
        HasResults = true;
        StatusText = "Loading site databases…";
        var cts = _cts = new CancellationTokenSource();
        var started = DateTime.UtcNow;
        double elapsed = 0;
        var options = new SearchOptions
        {
            Engines = engines,
            Categories = Categories.Where(c => c.IsSelected).Select(c => c.Id).ToHashSet(StringComparer.OrdinalIgnoreCase),
            IncludeNsfw = IncludeNsfw,
        };

        using var prober = new HttpProber(_services.Settings);
        var runner = new SearchRunner(_services.Registry, _services.Store, _services.Settings, prober);
        _refreshTimer.Start();
        try
        {
            await foreach (var ev in runner.RunAsync(username, options, cts.Token))
            {
                switch (ev)
                {
                    case SearchStarted s:
                        _totals = s.SitesPerEngine.ToDictionary();
                        StatusText = $"Checking {s.SitesPerEngine.Values.Sum():N0} sites…";
                        break;
                    case EngineFailed f:
                        StatusText = $"{f.Engine} failed: {f.Error}";
                        break;
                    case SiteChecked { Result: var r }:
                        Add(r);
                        break;
                    case SearchCompleted c:
                        elapsed = c.Elapsed.TotalSeconds;
                        FlushUpdates();
                        Progress = 100;
                        StatusText = $"{(c.Cancelled ? "Stopped" : "Done")} in {elapsed:0.0}s: {_checks:N0} checks, {FoundCount} accounts found.";
                        break;
                }
            }
        }
        catch (Exception ex)
        {
            StatusText = "Search failed: " + ex.Message;
        }
        finally
        {
            _refreshTimer.Stop();
            FlushUpdates();
            IsRunning = false;
            cts.Dispose();
            if (ReferenceEquals(_cts, cts)) _cts = null;
        }

        _lastReport = new SearchReport
        {
            Username = username,
            StartedUtc = started,
            ElapsedSeconds = elapsed,
            Engines = engines.ToList(),
            Results = _results.Raw.ToList(),
        };
        if (_results.Raw.Count > 0) SearchFinished?.Invoke(_lastReport);
    }

    private bool CanStop() => IsRunning;

    [RelayCommand(CanExecute = nameof(CanStop))]
    private void Stop() => _cts?.Cancel();

    private void Reset(string username)
    {
        _rows.Clear();
        Rows.Clear();
        _results = new ResultSet(username);
        _lastReport = null;
        _checks = 0;
        Progress = 0;
        FoundCount = UnknownCount = NotFoundCount = ErrorCount = 0;
        Filter = CheckStatus.Found;
    }

    private void Add(SiteResult r)
    {
        _checks++;
        var merged = _results.Add(r);
        if (_rows.TryGetValue(merged.Key, out var row)) row.Refresh();
        else
        {
            row = new SiteRow(merged);
            _rows[merged.Key] = row;
            Rows.Add(row);
        }
        _dirty = true;
    }

    private void FlushUpdates()
    {
        if (!_dirty) return;
        _dirty = false;
        FoundCount = _results.Count(CheckStatus.Found);
        UnknownCount = _results.Count(CheckStatus.Unknown);
        NotFoundCount = _results.Count(CheckStatus.NotFound);
        ErrorCount = _results.Count(CheckStatus.Error);
        var total = _totals.Values.Sum();
        Progress = total == 0 ? 0 : Math.Min(100, 100.0 * _checks / total);
        if (IsRunning) StatusText = $"{_checks:N0} / {total:N0} checks · {FoundCount} found so far…";
    }

    /// <summary>Shows a saved search from history.</summary>
    public void Load(SearchReport report)
    {
        if (IsRunning) return;
        Reset(report.Username);
        Username = report.Username;
        using (RowsView.DeferRefresh())
            foreach (var r in report.Results) Add(r);
        _dirty = true;
        FlushUpdates();
        Progress = 100;
        HasResults = true;
        _lastReport = report;
        StatusText = $"Saved search from {report.StartedUtc.ToLocalTime():g}: {FoundCount} accounts found.";
    }

    [RelayCommand]
    private void SelectEngines(string which)
    {
        foreach (var t in AllEngines.Where(t => t.IsEnabled))
            t.IsSelected = which switch
            {
                "all" => true,
                "none" => false,
                _ => Engines.Contains(t), // "default"
            };
    }

    [RelayCommand]
    private async Task SearchVariationAsync(string variation)
    {
        if (IsRunning) return;
        Username = variation;
        await SearchAsync();
    }

    [RelayCommand]
    private static void Open(string url) => Shell.OpenUrl(url);

    [RelayCommand]
    private static void Copy(string text)
    {
        try { Clipboard.SetText(text); } catch (System.Runtime.InteropServices.COMException) { }
    }

    [RelayCommand]
    private void Export(string format)
    {
        var report = _lastReport ?? (_results.Raw.Count > 0
            ? new SearchReport { Username = Footprint.Core.Username.Normalize(Username), Results = _results.Raw.ToList() }
            : null);
        if (report is null) return;
        var dialog = new SaveFileDialog
        {
            FileName = $"footprint-{report.Username}.{format}",
            Filter = format switch
            {
                "csv" => "CSV (*.csv)|*.csv",
                "html" => "HTML report (*.html)|*.html",
                _ => "JSON (*.json)|*.json",
            },
        };
        if (dialog.ShowDialog() != true) return;
        File.WriteAllText(dialog.FileName, format switch
        {
            "csv" => Reports.ToCsv(report),
            "html" => Reports.ToHtml(report),
            _ => Reports.ToJson(report),
        });
        if (format == "html") Shell.OpenUrl(dialog.FileName);
    }
}

/// <summary>Highest confidence first, then by site name.</summary>
internal sealed class SiteRowComparer : System.Collections.IComparer
{
    public int Compare(object? x, object? y)
    {
        if (x is not SiteRow a || y is not SiteRow b) return 0;
        var c = b.Confidence.CompareTo(a.Confidence);
        return c != 0 ? c : string.Compare(a.Site, b.Site, StringComparison.OrdinalIgnoreCase);
    }
}
