[Setup]
AppName=SmartDrive {#Role}
AppVersion={#AppVer}
VersionInfoVersion={#AppVer}.0
VersionInfoProductTextVersion={#AppVer} (build {#BuildNo})
AppVerName=SmartDrive {#Role} Setup
VersionInfoDescription=SmartDrive {#Role} Setup
OutputBaseFilename=SmartDrive-{#Role}-Setup
WizardStyle=modern
WizardSizePercent=115
DisableWelcomePage=no
DisableReadyPage=no
CreateAppDir=no
Uninstallable=no
UsePreviousSetupType=no
UsePreviousTasks=no
UsePreviousUserInfo=no
UsePreviousLanguage=no
AllowCancelDuringInstall=no
SetupLogging=no
ArchitecturesAllowed=x64compatible
ArchitecturesInstallIn64BitMode=x64compatible
MinVersion=10.0
Compression=lzma2
SolidCompression=yes
#ifdef Server
PrivilegesRequired=admin
PrivilegesRequiredOverridesAllowed=commandline
#else
PrivilegesRequired=lowest
#endif

[Files]
Source: "{#Stage}\drive.zip"; Flags: dontcopy
Source: "Launch.ps1"; Flags: dontcopy
#ifdef Server
Source: "..\..\tools\Host-Switches.ps1"; Flags: dontcopy
#endif

[Code]
var
  VerifyOnly: Boolean;
  Progress: TOutputProgressWizardPage;
  Access: TInputQueryWizardPage;
#ifdef Server
  Mode, Features, Services: TInputOptionWizardPage;
  Host, Appliance, Store, Sites, Canon, Network, Peer, Keys, OneDrive, Destination: TInputQueryWizardPage;
  Media, TLS: TInputFileWizardPage;
  SwitchPage: TWizardPage;
  Switches: TNewComboBox;
  Adapters: TArrayOfString;
  ExistingCount: Integer;
  SwitchInfo: TNewStaticText;
  RefreshButton, ManagerButton: TNewButton;
#endif

function SetEnv(Name, Value: String): Boolean;
  external 'SetEnvironmentVariableW@kernel32.dll stdcall';

procedure Put(Key, Value: String);
begin
  if not SetEnv('SD_' + Key, Trim(Value)) then RaiseException('Cannot prepare setup fields.');
end;

function InitializeSetup: Boolean;
var I: Integer;
begin
  { Both the switch picker and payload run in Windows PowerShell 5.1.
    A parent PowerShell 7 module path can hide Get-FileHash or load
    incompatible modules. Change only this installer process and its children. }
  if not SetEnv('PSModulePath', ExpandConstant('{sys}\WindowsPowerShell\v1.0\Modules')) then
    RaiseException('Cannot prepare Windows PowerShell modules.');
  VerifyOnly := False;
  for I := 1 to ParamCount do
    if Uppercase(ParamStr(I)) = '/VERIFYONLY' then VerifyOnly := True;
  Result := VerifyOnly or not WizardSilent;
#ifdef Server
  if not VerifyOnly and not IsAdminInstallMode then Result := False;
#endif
end;

#ifdef Server
function CreatingSwitch: Boolean;
begin
  Result := Switches.ItemIndex >= ExistingCount;
end;

function SelectedAdapter: String;
var Row: String;
begin
  Row := Adapters[Switches.ItemIndex - ExistingCount];
  Result := Copy(Row,38,Length(Row));
end;

function NewSwitchName: String;
begin
  Result := Trim(Host.Values[0]) + '-LAN';
end;

procedure RefreshSwitches(Sender: TObject);
var
  Code, I: Integer;
  Path, Args, Previous: String;
  Names: TArrayOfString;
begin
  Previous := Switches.Text;
  Switches.Items.Clear;
  SwitchInfo.Caption := 'Checking Hyper-V...';
  Path := ExpandConstant('{tmp}\switches.txt');
  Args := '-NoProfile -NonInteractive -ExecutionPolicy Bypass -File "' +
    ExpandConstant('{tmp}\Host-Switches.ps1') + '" -OutputFile "' + Path + '"';
  if not Exec(ExpandConstant('{sys}\WindowsPowerShell\v1.0\powershell.exe'),Args,
    ExpandConstant('{tmp}'),SW_HIDE,ewWaitUntilTerminated,Code) or (Code <> 0) then begin
    SwitchInfo.Caption := 'Could not read Hyper-V. Check administrator access and the Hyper-V PowerShell tools, then refresh.';
    exit;
  end;
  if LoadStringsFromFile(Path, Names) then
    for I := 0 to GetArrayLength(Names) - 1 do
      if Trim(Names[I]) <> '' then Switches.Items.Add(Names[I]);
  ExistingCount := Switches.Items.Count;
  if LoadStringsFromFile(Path + '.adapters', Adapters) then
    for I := 0 to GetArrayLength(Adapters) - 1 do begin
      if Pos('|',Adapters[I]) <> 37 then break;
      Switches.Items.Add('Create external switch on ' + Copy(Adapters[I],38,Length(Adapters[I])));
    end;
  if Switches.Items.Count = 0 then begin
    SwitchInfo.Caption := 'No connected switch or available wired adapter was found. Check the LAN cable and Hyper-V bindings, then refresh.';
    exit;
  end;
  Switches.ItemIndex := Switches.Items.IndexOf(Previous);
  if (Switches.ItemIndex < 0) and (ExistingCount = 1) then Switches.ItemIndex := 0;
  SwitchInfo.Caption := 'Reuse a switch or create one on a wired LAN adapter. Creating a switch can disconnect POS and remote access. Use the local console during a maintenance window. The host will share the adapter.';
end;

procedure OpenManager(Sender: TObject);
var Code: Integer;
begin
  if not Exec(ExpandConstant('{sys}\mmc.exe'), '"' + ExpandConstant('{sys}\virtmgmt.msc') + '"',
      '', SW_SHOW, ewNoWait, Code) then MsgBox('Open Hyper-V Manager from Start.', mbError, MB_OK);
end;
#endif

procedure InitializeWizard;
begin
  Progress := CreateOutputProgressPage('Checking SmartDrive', 'Please leave this window open.');
#ifdef Server
  Mode := CreateInputOptionPage(wpWelcome, 'Set up a SmartDrive server',
    'Choose a new appliance or a Windows installation.',
    'SmartDrive OS includes file sharing, scanner intake, Office previews, cross-store sync and company OneDrive backup. Setup starts a new VM on this Hyper-V host.', True, False);
  Mode.Add('SmartDrive OS  -  create and start the included appliance');
  Mode.Add('Windows host  -  create a VM for a licensed Windows ISO');
  Mode.Add('Windows guest  -  install shares and SmartDrive services');
  Mode.SelectedValueIndex := 0;
  Host := CreateInputQueryPage(Mode.ID, 'Virtual machine', 'Create a Generation 2 VM with Secure Boot and TPM.',
    'Reserve the data capacity plus 5 GiB for SmartDrive OS or 85 GiB for Windows. SmartDrive OS uses the VM name as its hostname (15 characters maximum).');
  Host.Add('New VM name', False); Host.Values[0] := 'DeckersDrive';
  Host.Add('Parent folder on the host', False); Host.Values[1] := 'D:\SmartDrive';
  Host.Add('Maximum data disk size in GB', False); Host.Values[2] := '300';
  ExtractTemporaryFile('Host-Switches.ps1');
  SwitchPage := CreateCustomPage(Host.ID,'Store network','Select a switch or create one on a connected Ethernet adapter.');
  Switches := TNewComboBox.Create(SwitchPage);
  Switches.Parent := SwitchPage.Surface;
  Switches.Style := csDropDownList;
  Switches.Width := SwitchPage.SurfaceWidth;
  SwitchInfo := TNewStaticText.Create(SwitchPage);
  SwitchInfo.Parent := SwitchPage.Surface;
  SwitchInfo.AutoSize := False;
  SwitchInfo.WordWrap := True;
  SwitchInfo.SetBounds(0,ScaleY(38),SwitchPage.SurfaceWidth,ScaleY(84));
  RefreshButton := TNewButton.Create(SwitchPage);
  RefreshButton.Parent := SwitchPage.Surface;
  RefreshButton.SetBounds(0,ScaleY(132),ScaleX(96),ScaleY(26));
  RefreshButton.Caption := 'Refresh';
  RefreshButton.OnClick := @RefreshSwitches;
  ManagerButton := TNewButton.Create(SwitchPage);
  ManagerButton.Parent := SwitchPage.Surface;
  ManagerButton.SetBounds(ScaleX(110),ScaleY(132),ScaleX(184),ScaleY(26));
  ManagerButton.Caption := 'Open Hyper-V Manager';
  ManagerButton.OnClick := @OpenManager;
  Media := CreateInputFilePage(SwitchPage.ID, 'Windows installation media', 'Select your licensed Windows ISO.',
    'Setup attaches the ISO and leaves the new VM powered off. It does not install Windows or format a disk.');
  Media.Add('Windows ISO on a local drive', 'Windows ISO|*.iso', '.iso');
  if FileExists(ExpandConstant('{src}\Windows11.iso')) then
    Media.Values[0] := ExpandConstant('{src}\Windows11.iso');
  Appliance := CreateInputQueryPage(Media.ID, 'SmartDrive OS store', 'Set up the first boot using DHCP and an existing HTTPS connector.',
    'Use a unique VM name and reserve its DHCP lease after startup. Enter the private address of the computer forwarding approved HTTPS traffic to SmartDrive.');
  Appliance.Add('Store name', False);
  Appliance.Add('SmartStock store ID', False);
  Appliance.Add('Share name', False); Appliance.Values[2] := 'DeckersDrive';
  Appliance.Add('HTTPS connector IPv4 address', False);
  Store := CreateInputQueryPage(Appliance.ID, 'Store and storage', 'Install on a new Windows guest with a prepared data volume.',
    'Use the actual SmartStock location ID. Install Node.js 24 for all users and enable Microsoft Defender first.');
  Store.Add('Store name', False);
  Store.Add('SmartStock store ID', False);
  Store.Add('Share name', False); Store.Values[2] := 'DeckersDrive';
  Store.Add('Parent folder on the guest', False); Store.Values[3] := 'D:\Shares';
  Sites := CreateInputQueryPage(Store.ID, 'Network and employee access', 'Enter approved addresses without URL paths.',
    'Use a private IPv4 subnet for file sharing. Enter the HTTPS origins used by SmartDrive and SmartStock.');
  Sites.Add('Client network (for example 192.168.1.0/24)', False);
  Sites.Add('Public SmartDrive HTTPS address', False);
  Sites.Add('Employee HTTPS origin', False);
  Sites.Add('SmartStock employee server HTTPS address', False);
  Services := CreateInputOptionPage(Sites.ID,'SmartDrive OS services','Choose optional services for this store.',
    'Office previews and encrypted SMB3 scanner intake are included. Add copiers in Management. Scans wait for current ClamAV definitions. Credentials for selected services are transferred on a temporary private DVD.',False,False);
  Services.Add('Synchronize with a second store through its HTTPS tunnel');
  Services.Add('Back up selected folders to company OneDrive');
  Services.Add('Receive scans from legacy Canon copiers on an isolated SMB1 network');
  Canon := CreateInputQueryPage(Services.ID,'Isolated Canon intake','SMB1 carries unencrypted scans. The copier must support NTLMv2.',
    'Use a separate, unrouted network. Enter a fixed receiver address and choose ONE existing external switch without host access or a tagged copier VLAN on the staff switch. Setup adds a second VM adapter.');
  Canon.Add('Receiver IPv4 address and prefix (for example 192.168.80.1/24)',False);
  Canon.Add('Dedicated Hyper-V switch name (leave blank for VLAN)',False);
  Canon.Add('Copier VLAN ID on the configured trunk (2 to 4094, or blank)',False);
  Features := CreateInputOptionPage(Canon.ID,'Server options','Choose the features for this store.',
    'By default the existing tunnel connector runs in the guest and forwards to http://127.0.0.1:4178. Configure Cloudflare routes and Access separately.',False,False);
  Features.Add('The connector runs on another machine (requires origin TLS)');
  Features.Add('Synchronize with a second store through its HTTPS tunnel');
  Features.Add('Enable Office previews (requires installed LibreOffice)');
  Network := CreateInputQueryPage(Features.ID,'HTTPS tunnel origin','Allow only the designated connector.',
    'Provide reserved private IP addresses. The origin certificate must match the hostname used by the connector.');
  Network.Add('Guest listening IP',False); Network.Add('Connector IP',False);
  TLS := CreateInputFilePage(Network.ID,'Origin certificates','Select the existing certificate and matching private key.',
    'Keep both files outside the shared drive in a protected permanent location.');
  TLS.Add('Certificate','Certificate|*.pem;*.crt|All files|*.*','.pem');
  TLS.Add('Private key','Key|*.pem;*.key|All files|*.*','.pem');
  Peer := CreateInputQueryPage(TLS.ID,'Remote store','Keep a verified local copy for offline access.',
    'This also authorizes the paired server to copy this entire store. Employees need the corresponding store assignment.');
  Peer.Add('Remote store name',False); Peer.Add('Remote SmartStock store ID',False);
  Peer.Add('Remote private tunnel HTTPS origin',False);
  Keys := CreateInputQueryPage(Peer.ID,'Server credentials','Use the protected values issued for this store pair.',
    'Use distinct 64-character lowercase hexadecimal keys. Swap the local and remote keys at the other store.');
  Keys.Add('Local publishing key',True); Keys.Add('Remote publishing key',True);
  Keys.Add('Remote Cloudflare Access client ID',True); Keys.Add('Remote Cloudflare Access client secret',True);
  OneDrive := CreateInputQueryPage(Keys.ID,'Company OneDrive','Use the approved Microsoft application for this store.',
    'Enter the application secret value. Grant this application access to the dedicated backup location before starting backups.');
  OneDrive.Add('Microsoft tenant ID',False);
  OneDrive.Add('Application (client) ID',False);
  OneDrive.Add('Application secret value',True);
  Destination := CreateInputQueryPage(OneDrive.ID,'OneDrive backup folder','Enter Microsoft Graph IDs for the company backup folder.',
    'Use a dedicated folder for this store. After setup, select folders in Management. Backups are versioned and local deletions leave existing versions in OneDrive.');
  Destination.Add('Drive ID',False);
  Destination.Add('Backup folder item ID',False);
#else
  Access := CreateInputQueryPage(wpWelcome,'Connect this workstation','Run as the Windows user who needs the shared drive.',
    'Sign in to the store LAN. Ask a manager for a one-time workstation code. Setup saves access in Windows Credential Manager and adds Files and Web desktop shortcuts.');
  Access.Add('Approved SmartDrive HTTPS address',False);
  Access.Add('Unused drive letter (D through Z)',False); Access.Values[1] := 'S';
  Access.Add('One-time enrollment code',True);
#endif
end;

#ifdef Server
function SkipServerPage(PageID: Integer): Boolean;
begin
  if Mode.SelectedValueIndex = 0 then Result := (PageID = Media.ID) or (PageID = Store.ID) or
    ((PageID = Canon.ID) and not Services.Values[2]) or
    ((PageID >= Features.ID) and (PageID <= TLS.ID)) or
    (((PageID = Peer.ID) or (PageID = Keys.ID)) and not Services.Values[0]) or
    (((PageID = OneDrive.ID) or (PageID = Destination.ID)) and not Services.Values[1])
  else if Mode.SelectedValueIndex = 1 then Result := (PageID >= Appliance.ID) and (PageID <= Destination.ID)
  else Result := (PageID = Host.ID) or (PageID = SwitchPage.ID) or (PageID = Media.ID) or (PageID = Appliance.ID) or
    (PageID = Services.ID) or (PageID = Canon.ID) or (PageID = OneDrive.ID) or (PageID = Destination.ID) or
    (((PageID = Network.ID) or (PageID = TLS.ID)) and not Features.Values[0]) or
    (((PageID = Peer.ID) or (PageID = Keys.ID)) and not Features.Values[1]);
end;
#endif

function ShouldSkipPage(PageID: Integer): Boolean;
begin
  Result := False;
  if VerifyOnly then begin Result := PageID >= 100; exit; end;
#ifdef Server
  Result := SkipServerPage(PageID);
#endif
end;

function Complete(Page: TInputQueryWizardPage; Count: Integer): Boolean;
var I: Integer;
begin
  Result := True;
  for I := 0 to Count - 1 do if Trim(Page.Values[I]) = '' then Result := False;
end;

function NextButtonClick(CurPageID: Integer): Boolean;
begin
  Result := True;
  if VerifyOnly then exit;
#ifdef Server
  if CurPageID = Host.ID then begin
    Result := Complete(Host,3);
    if Result and (Copy(Trim(Host.Values[1]),2,2) = ':\') and
      DirExists(AddBackslash(Trim(Host.Values[1])) + Trim(Host.Values[0])) then begin
      Result := False;
      MsgBox('That VM folder already exists. Choose a new VM name or parent folder. Setup preserves the existing installation.',mbError,MB_OK);
      exit;
    end;
  end;
  if (CurPageID = SwitchPage.ID) and (Switches.ItemIndex < 0) then begin
    Result := False;
    MsgBox('Choose a switch or a wired adapter from the list. If the list is empty, check the network and click Refresh.', mbError, MB_OK);
    exit;
  end;
  if CurPageID = Media.ID then Result := FileExists(Media.Values[0]);
  if CurPageID = Appliance.ID then Result := Complete(Appliance,4);
  if CurPageID = Store.ID then Result := Complete(Store,4);
  if CurPageID = Sites.ID then Result := Complete(Sites,4);
  if CurPageID = Canon.ID then begin
    if (Trim(Canon.Values[0]) = '') or ((Trim(Canon.Values[1]) = '') = (Trim(Canon.Values[2]) = '')) then begin
      Result := False;
      MsgBox('Enter the receiver address and either a dedicated switch name or a VLAN ID.',mbError,MB_OK);
      exit;
    end;
    Result := MsgBox('Confirm that the physical switch or VLAN is isolated from staff, POS and internet traffic. SMB1 scans can be read in transit. Setup cannot verify physical isolation. Continue?',
      mbConfirmation,MB_YESNO or MB_DEFBUTTON2) = IDYES;
    exit;
  end;
  if CurPageID = Network.ID then Result := Complete(Network,2);
  if CurPageID = TLS.ID then Result := FileExists(TLS.Values[0]) and FileExists(TLS.Values[1]);
  if CurPageID = Peer.ID then Result := Complete(Peer,3);
  if CurPageID = Keys.ID then Result := Complete(Keys,4);
  if CurPageID = OneDrive.ID then Result := Complete(OneDrive,3);
  if CurPageID = Destination.ID then Result := Complete(Destination,2);
  if (CurPageID = wpReady) and (Mode.SelectedValueIndex <> 2) and CreatingSwitch then begin
    Result := MsgBox('Create ' + NewSwitchName + ' on ' + SelectedAdapter + ' with Windows host access?' + #13#10#13#10 +
      'POS traffic and remote sessions may disconnect. Confirm local console access and a maintenance window before continuing. The switch will remain if VM setup fails.',
      mbConfirmation, MB_YESNO or MB_DEFBUTTON2) = IDYES;
    exit;
  end;
#else
  if CurPageID = Access.ID then Result := Complete(Access,3);
#endif
  if not Result then MsgBox('Fill in all fields and check any selected file paths.',mbError,MB_OK);
end;

function UpdateReadyMemo(Space, NewLine, A, B, C, D, E, F: String): String;
begin
  Result := 'Verify the embedded setup payload.';
  if VerifyOnly then exit;
#ifdef Server
  if Mode.SelectedValueIndex = 0 then begin
    Result := 'Start SmartDrive OS on ' + Host.Values[0] + ' in ' + Host.Values[1] + NewLine +
      '2 processors, 2 GiB memory, ' + Host.Values[2] + ' GB separate data disk' + NewLine +
      Appliance.Values[0] + ' (store ' + Appliance.Values[1] + ')  |  Share: ' + Appliance.Values[2] + NewLine +
      Switches.Text + '  |  LAN: ' + Sites.Values[0] + NewLine +
      Sites.Values[1] + '  |  Connector: ' + Appliance.Values[3] + NewLine +
      'Configure DNS and the external HTTPS route after setup.';
    if Services.Values[0] then Result := Result + NewLine + 'Exchange entire store copies with ' + Peer.Values[0] + ' at ' + Peer.Values[2];
    if Services.Values[1] then Result := Result + NewLine + 'Connect OneDrive. Choose folders after setup.';
    if Services.Values[2] then begin
      Result := Result + NewLine + 'Isolated Canon SMB1 receiver ' + Canon.Values[0];
      if Trim(Canon.Values[1]) <> '' then Result := Result + ' on ' + Canon.Values[1]
      else Result := Result + ' on VLAN ' + Canon.Values[2];
    end;
    if CreatingSwitch then Result := Result + NewLine + 'New switch: ' + NewSwitchName + ' (shared with Windows host)';
  end else if Mode.SelectedValueIndex = 1 then begin
    Result := 'Create ' + Host.Values[0] + ' in ' + Host.Values[1] + NewLine +
      'Data disk: ' + Host.Values[2] + ' GB  |  Windows disk: 80 GiB' + NewLine +
      Switches.Text + NewLine + Media.Values[0];
    if CreatingSwitch then Result := Result + NewLine + 'New switch: ' + NewSwitchName + ' (shared with Windows host)';
  end else begin
    Result := 'Install ' + Store.Values[2] + ' for ' + Store.Values[0] + ' (store ' + Store.Values[1] + ')' + NewLine +
      'Data: ' + Store.Values[3] + NewLine + 'LAN: ' + Sites.Values[0] + NewLine + Sites.Values[1] + NewLine +
      'Create local groups, shares, firewall rules and two Windows services. Services remain stopped for review.';
    if Features.Values[1] then Result := Result + NewLine + 'Exchange entire store copies with ' + Peer.Values[0] + ' at ' + Peer.Values[2];
  end;
#else
  Result := 'Enroll this Windows profile at ' + Access.Values[0] + NewLine +
    'Map drive ' + Uppercase(Access.Values[1]) + ': and create desktop shortcuts.' + NewLine +
    'Only continue if the address belongs to your store.';
#endif
end;

procedure PrepareFields;
begin
#ifdef Server
  Put('Publish',''); Put('Token',''); Put('ClientId',''); Put('ClientSecret',''); Put('AppSecret','');
  Put('Canon','no'); Put('CanonReceiver',''); Put('CanonSwitch',''); Put('CanonVlan','');
  if Mode.SelectedValueIndex <> 2 then begin
    Put('Mode','Host'); Put('VM',Host.Values[0]); Put('Root',Host.Values[1]);
    if Mode.SelectedValueIndex = 0 then begin
      Put('Mode','Appliance'); Put('Name',Appliance.Values[0]); Put('Local',Appliance.Values[1]);
      Put('Share',Appliance.Values[2]); Put('Connector',Appliance.Values[3]); Put('LAN',Sites.Values[0]);
      Put('Public',Sites.Values[1]); Put('Employee',Sites.Values[2]); Put('API',Sites.Values[3]);
      Put('Remote',''); Put('OneDrive','no');
      if Services.Values[2] then begin
        Put('Canon','yes'); Put('CanonReceiver',Trim(Canon.Values[0]));
        Put('CanonSwitch',Trim(Canon.Values[1])); Put('CanonVlan',Trim(Canon.Values[2]));
      end;
      if Services.Values[0] then begin
        Put('RemoteName',Peer.Values[0]); Put('Remote',Peer.Values[1]); Put('Peer',Peer.Values[2]);
        Put('Publish',Keys.Values[0]); Put('Token',Keys.Values[1]);
        Put('ClientId',Keys.Values[2]); Put('ClientSecret',Keys.Values[3]);
      end;
      if Services.Values[1] then begin
        Put('OneDrive','yes'); Put('Tenant',OneDrive.Values[0]); Put('AppId',OneDrive.Values[1]);
        Put('AppSecret',OneDrive.Values[2]); Put('DriveId',Destination.Values[0]); Put('FolderId',Destination.Values[1]);
      end;
    end;
    Put('GB',Host.Values[2]); Put('Switch',Switches.Text); Put('ISO',Media.Values[0]);
    Put('CreateSwitch','no');
    if CreatingSwitch then begin
      Put('Switch',NewSwitchName);
      Put('AdapterName',SelectedAdapter);
      Put('AdapterId',Copy(Adapters[Switches.ItemIndex - ExistingCount],1,36));
      Put('CreateSwitch','confirmed');
    end;
    Put('MediaPath', ExpandConstant('{src}\Windows11.iso'));
  end else begin
    Put('Mode','Guest'); Put('Name',Store.Values[0]); Put('Local',Store.Values[1]);
    Put('Share',Store.Values[2]); Put('Parent',Store.Values[3]); Put('LAN',Sites.Values[0]);
    Put('Public',Sites.Values[1]); Put('Employee',Sites.Values[2]); Put('API',Sites.Values[3]);
    Put('Remote',''); Put('Listen',''); Put('Office','no');
    if Features.Values[0] then begin
      Put('Listen',Network.Values[0]); Put('Connector',Network.Values[1]);
      Put('Cert',TLS.Values[0]); Put('Key',TLS.Values[1]);
    end;
    if Features.Values[1] then begin
      Put('RemoteName',Peer.Values[0]); Put('Remote',Peer.Values[1]); Put('Peer',Peer.Values[2]);
      Put('Publish',Keys.Values[0]); Put('Token',Keys.Values[1]);
      Put('ClientId',Keys.Values[2]); Put('ClientSecret',Keys.Values[3]);
    end;
    if Features.Values[2] then Put('Office','yes');
  end;
#else
  Put('Public',Access.Values[0]); Put('Letter',Uppercase(Access.Values[1])); Put('Code',Access.Values[2]);
#endif
end;

#ifdef Server
procedure VerifyServicePages;
begin
  if (Mode.SelectedValueIndex <> 0) or SkipServerPage(Services.ID) or
    not SkipServerPage(Keys.ID) or not SkipServerPage(OneDrive.ID) or
    not SkipServerPage(Canon.ID) or not SkipServerPage(Media.ID) or not SkipServerPage(TLS.ID) then
    RaiseException('Unexpected SmartDrive OS setup defaults.');
  Services.Values[0] := True;
  Services.Values[1] := True;
  Services.Values[2] := True;
  Canon.Values[0] := '192.168.80.1/24'; Canon.Values[2] := '80';
  if SkipServerPage(Peer.ID) or SkipServerPage(Keys.ID) or
    SkipServerPage(Canon.ID) or SkipServerPage(OneDrive.ID) or SkipServerPage(Destination.ID) then
    RaiseException('Optional service pages are missing.');
  Peer.Values[1] := '2'; Keys.Values[3] := 'fixture-access';
  OneDrive.Values[2] := 'fixture-backup'; Destination.Values[1] := 'fixture-destination';
  PrepareFields;
  if (GetEnv('SD_Mode') <> 'Appliance') or (GetEnv('SD_Remote') <> '2') or
    (GetEnv('SD_Canon') <> 'yes') or (GetEnv('SD_CanonReceiver') <> '192.168.80.1/24') or
    (GetEnv('SD_CanonVlan') <> '80') or (GetEnv('SD_CanonSwitch') <> '') or
    (GetEnv('SD_ClientSecret') <> 'fixture-access') or (GetEnv('SD_OneDrive') <> 'yes') or
    (GetEnv('SD_AppSecret') <> 'fixture-backup') or (GetEnv('SD_FolderId') <> 'fixture-destination') then
    RaiseException('Cloud service settings were not passed to the installer.');
  Services.Values[0] := False; Services.Values[1] := False; Services.Values[2] := False;
  Keys.Values[3] := ''; OneDrive.Values[2] := '';
  PrepareFields;
  if (GetEnv('SD_Remote') <> '') or (GetEnv('SD_OneDrive') <> 'no') or
    (GetEnv('SD_Canon') <> 'no') or (GetEnv('SD_CanonReceiver') <> '') or (GetEnv('SD_CanonVlan') <> '') or
    (GetEnv('SD_ClientSecret') <> '') or (GetEnv('SD_AppSecret') <> '') then
    RaiseException('Unselected settings remained enabled.');
  Mode.SelectedValueIndex := 1;
  if not SkipServerPage(Services.ID) or not SkipServerPage(Canon.ID) or not SkipServerPage(Destination.ID) then
    RaiseException('Unexpected appliance services in Windows host mode.');
  Mode.SelectedValueIndex := 2;
  if not SkipServerPage(Services.ID) or not SkipServerPage(Canon.ID) or not SkipServerPage(OneDrive.ID) or SkipServerPage(Features.ID) then
    RaiseException('Unexpected Windows guest service pages.');
  Mode.SelectedValueIndex := 0;
end;
#endif

function PrepareToInstall(var NeedsRestart: Boolean): String;
var
  Params, Detail: String;
  Status: Integer;
  Lines: TArrayOfString;
begin
  Result := '';
  Progress.Show;
  try
    Progress.SetText('Validating the {#Role} package and requested settings...', '');
#ifdef Server
    if not VerifyOnly and (Mode.SelectedValueIndex = 0) then
      Progress.SetText('Verifying SmartDrive OS and starting the appliance...', 'First boot can take up to five minutes. Keep this window open.');
#endif
    DeleteFile(ExpandConstant('{tmp}\failure.txt'));
    ExtractTemporaryFile('drive.zip');
    ExtractTemporaryFile('Launch.ps1');
    Params := '-NoLogo -NoProfile -NonInteractive -ExecutionPolicy Bypass -File "' + ExpandConstant('{tmp}\Launch.ps1') + '" -Role {#Role}';
    if VerifyOnly then begin
#ifdef Server
      VerifyServicePages;
#endif
      Params := Params + ' -VerifyOnly';
    end else PrepareFields;
    if not Exec(ExpandConstant('{sys}\WindowsPowerShell\v1.0\powershell.exe'),Params,ExpandConstant('{tmp}'),SW_HIDE,ewWaitUntilTerminated,Status) or (Status <> 0) then begin
      Detail := 'Setup could not complete.';
      if LoadStringsFromFile(ExpandConstant('{tmp}\failure.txt'),Lines) then
        if GetArrayLength(Lines) > 0 then Detail := Lines[0];
      Result := Detail + #13#10 + 'Review any partial changes before retrying. Setup preserves existing data.';
      Log('SmartDrive payload check or setup failed.');
    end else begin
      if VerifyOnly then begin
        Detail := '';
        if LoadStringsFromFile(ExpandConstant('{tmp}\failure.txt'),Lines) then
          if GetArrayLength(Lines) > 0 then Detail := Lines[0];
        if Detail <> 'Hyper-V ' + #233 + ' switch unavailable.' then begin
          Result := 'Setup error text verification failed.';
          exit;
        end;
      end;
      Log('SmartDrive {#Role} payload completed successfully.');
    end;
  finally
    Put('Code',''); Put('Publish',''); Put('Token',''); Put('ClientId',''); Put('ClientSecret','');
    Put('AppSecret','');
    Progress.Hide;
  end;
end;

procedure CurPageChanged(CurPageID: Integer);
begin
#ifdef Server
  if (not VerifyOnly) and (CurPageID = SwitchPage.ID) then RefreshSwitches(nil);
#endif
  if VerifyOnly or (CurPageID <> wpFinished) then exit;
#ifdef Server
  if Mode.SelectedValueIndex = 0 then
    WizardForm.FinishedLabel.Caption := 'SmartDrive OS started. Open ' + Host.Values[0] + ' in Hyper-V Manager for the IP address and TLS fingerprint. Reserve the lease, configure DNS and the HTTPS connector, then verify employee sign-in at ' + Sites.Values[1] + '/employees/drive/.'
  else if Mode.SelectedValueIndex = 1 then
    WizardForm.FinishedLabel.Caption := 'The VM is powered off. Install Windows on the 80 GiB system disk. Prepare the separate data volume, install Node.js 24, and run this installer in the guest.'
  else WizardForm.FinishedLabel.Caption := 'Review the configuration and tunnel route before starting SmartDrive. Open the management shortcut as an administrator and verify employee access before enrollment.';
#else
  WizardForm.FinishedLabel.Caption := 'Open SmartDrive Files for the mapped drive or SmartDrive Web for remote store copies and previews.';
#endif
end;
