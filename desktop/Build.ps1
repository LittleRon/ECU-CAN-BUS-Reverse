param([string]$Output = (Join-Path $PSScriptRoot 'CAN-Signal-Lab.exe'))

$ErrorActionPreference = 'Stop'
$framework = Join-Path $env:windir 'Microsoft.NET\Framework64\v4.0.30319'
$compiler = Join-Path $framework 'csc.exe'
$wpf = Join-Path $framework 'WPF'
$winmd = Join-Path $env:windir 'System32\WinMetadata'
$runtime = Join-Path $env:windir 'Microsoft.NET\assembly\GAC_MSIL\System.Runtime\v4.0_4.0.0.0__b03f5f7f11d50a3a\System.Runtime.dll'
$sources = Get-ChildItem -LiteralPath $PSScriptRoot -Filter '*.cs' | ForEach-Object FullName
$references = @(
    (Join-Path $wpf 'PresentationCore.dll')
    (Join-Path $wpf 'PresentationFramework.dll')
    (Join-Path $wpf 'WindowsBase.dll')
    (Join-Path $framework 'System.Xaml.dll')
    $runtime
    (Join-Path $framework 'System.Runtime.InteropServices.WindowsRuntime.dll')
    (Join-Path $winmd 'Windows.Foundation.winmd')
    (Join-Path $winmd 'Windows.Devices.winmd')
    (Join-Path $winmd 'Windows.Networking.winmd')
    (Join-Path $winmd 'Windows.Storage.winmd')
    (Join-Path $winmd 'Windows.System.winmd')
    'System.Net.Http.dll'
    'System.Web.Extensions.dll'
) | ForEach-Object { '/reference:' + $_ }
$outputFullPath = [IO.Path]::GetFullPath($Output)
$resource = '/resource:' + (Join-Path $PSScriptRoot 'Main.xaml') + ',CanSignalLab.Main.xaml'
& $compiler '/nologo' '/target:winexe' '/platform:anycpu' '/optimize+' '/codepage:65001' @references $resource ('/out:' + $outputFullPath) @sources
if ($LASTEXITCODE -ne 0) { throw "Compilation failed ($LASTEXITCODE)." }
Write-Output $outputFullPath
