using CommunityToolkit.Mvvm.ComponentModel;

namespace Footprint.App.ViewModels;

/// <summary>A selectable chip (engine, category...).</summary>
public sealed partial class Toggle(string id, string label, bool isSelected = false) : ObservableObject
{
    public string Id { get; } = id;
    public string Label { get; } = label;

    [ObservableProperty] private bool _isSelected = isSelected;
    [ObservableProperty] private bool _isEnabled = true;
    [ObservableProperty] private string _tooltip = "";
}
