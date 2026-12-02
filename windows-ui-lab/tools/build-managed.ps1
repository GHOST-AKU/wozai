param(
    [Parameter(Mandatory)][ValidateSet('wpf48','wpf-ui','wpf-mica','wpf-material','wpf-net10','winforms','avalonia-aot','handycontrol')][string]$Variant,
    [Parameter(Mandatory)][string]$Output
)
$ErrorActionPreference = 'Stop'
$PSNativeCommandUseErrorActionPreference = $true
$lab = Split-Path $PSScriptRoot -Parent
$outputPath = [IO.Path]::GetFullPath($Output)
$project = Join-Path $lab 'wpf/WpfLab.csproj'
$arguments = @()
switch ($Variant) {
    'wpf-ui' { $arguments += '-p:LabTheme=fluent' }
    'wpf-mica' { $arguments += '-p:LabTheme=mica' }
    'wpf-material' { $arguments += '-p:LabTheme=material' }
    'wpf-net10' {
        $arguments += @('-p:LabTheme=fluent', '-p:LabModern=true', '-r', 'win-x64', '--self-contained', 'true')
    }
    'winforms' { $project = Join-Path $lab 'winforms/FormsLab.csproj' }
    'avalonia-aot' { $project = Join-Path $lab 'avalonia/AvaloniaLab.csproj' }
    'handycontrol' { $project = Join-Path $lab 'handy/ChatLab.csproj' }
}

dotnet publish $project -c Release -o $outputPath @arguments
$assets = Join-Path (Split-Path $project -Parent) 'obj/project.assets.json'
python (Join-Path $PSScriptRoot 'nuget-notices.py') $assets $outputPath
