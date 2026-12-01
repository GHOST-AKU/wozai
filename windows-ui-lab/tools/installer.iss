[Setup]
AppId=WoZai.Windows.UiLab
AppName=WoZai Windows UI Lab
AppVersion=0.4.0-preview.22
DefaultDirName={localappdata}\Programs\WoZai Windows UI Lab
DefaultGroupName=WoZai Windows UI Lab
PrivilegesRequired=lowest
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
MinVersion=10.0.19041
OutputDir={#OutDir}
OutputBaseFilename={#OutputName}
Compression=lzma2
SolidCompression=yes
UninstallDisplayIcon={app}\WozaiUiLab.exe

[Files]
Source: "{#SourceDir}\*"; DestDir: "{app}"; Flags: ignoreversion recursesubdirs createallsubdirs

[Icons]
Name: "{group}\WoZai Windows UI Lab"; Filename: "{app}\WozaiUiLab.exe"
