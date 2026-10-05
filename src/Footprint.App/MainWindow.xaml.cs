using System.Windows;
using Footprint.App.ViewModels;

namespace Footprint.App;

public partial class MainWindow : Window
{
    private readonly MainViewModel _vm = new(new AppServices());

    public MainWindow()
    {
        InitializeComponent();
        DataContext = _vm;
        Loaded += async (_, _) => await _vm.InitializeAsync();
    }
}
