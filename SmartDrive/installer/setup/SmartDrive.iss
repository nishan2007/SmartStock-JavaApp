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
  Mode, Features: TInputOptionWizardPage;
  Host, Store, Sites, Network, Peer, Keys: TInputQueryWizardPage;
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
  Mode := CreateInputOptionPage(wpWelcome, 'Choose where you are running setup',
    'Use this installer twice for a new virtual server.',
    'First create the VM on the host. Install licensed Windows and prepare its data volume, then run this file inside the guest.', True, False);
  Mode.Add('Hyper-V host  -  create a new virtual machine');
  Mode.Add('Windows guest  -  install shares and SmartDrive services');
  Mode.SelectedValueIndex := 0;
  Host := CreateInputQueryPage(Mode.ID, 'Virtual machine', 'Create a Generation 2 VM with Secure Boot and TPM.',
    'Use an existing external switch or create one in the next step. Allow the data capacity plus 85 GiB for Windows and headroom.');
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
  Store := CreateInputQueryPage(Media.ID, 'Store and storage', 'Install on a new Windows guest with a prepared data volume.',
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
  Features := CreateInputOptionPage(Sites.ID,'Server options','Choose the features for this store.',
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
#else
  Access := CreateInputQueryPage(wpWelcome,'Connect this workstation','Run as the Windows user who needs the shared drive.',
    'Sign in to the store LAN. Ask a manager for a one-time workstation code. Setup saves access in Windows Credential Manager and adds Files and Web desktop shortcuts.');
  Access.Add('Approved SmartDrive HTTPS address',False);
  Access.Add('Unused drive letter (D through Z)',False); Access.Values[1] := 'S';
  Access.Add('One-time enrollment code',True);
#endif
end;

function ShouldSkipPage(PageID: Integer): Boolean;
begin
  Result := False;
  if VerifyOnly then begin Result := PageID >= 100; exit; end;
#ifdef Server
  if Mode.SelectedValueIndex = 0 then Result := (PageID >= Store.ID) and (PageID <= Keys.ID)
  else Result := (PageID = Host.ID) or (PageID = SwitchPage.ID) or (PageID = Media.ID) or
    (((PageID = Network.ID) or (PageID = TLS.ID)) and not Features.Values[0]) or
    (((PageID = Peer.ID) or (PageID = Keys.ID)) and not Features.Values[1]);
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
  if CurPageID = Host.ID then Result := Complete(Host,3);
  if (CurPageID = SwitchPage.ID) and (Switches.ItemIndex < 0) then begin
    Result := False;
    MsgBox('Choose a switch or a wired adapter from the list. If the list is empty, check the network and click Refresh.', mbError, MB_OK);
    exit;
  end;
  if CurPageID = Media.ID then Result := FileExists(Media.Values[0]);
  if CurPageID = Store.ID then Result := Complete(Store,4);
  if CurPageID = Sites.ID then Result := Complete(Sites,4);
  if CurPageID = Network.ID then Result := Complete(Network,2);
  if CurPageID = TLS.ID then Result := FileExists(TLS.Values[0]) and FileExists(TLS.Values[1]);
  if CurPageID = Peer.ID then Result := Complete(Peer,3);
  if CurPageID = Keys.ID then Result := Complete(Keys,4);
  if (CurPageID = wpReady) and (Mode.SelectedValueIndex = 0) and CreatingSwitch then begin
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
  if Mode.SelectedValueIndex = 0 then begin
    Put('Mode','Host'); Put('VM',Host.Values[0]); Put('Root',Host.Values[1]);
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
    DeleteFile(ExpandConstant('{tmp}\failure.txt'));
    ExtractTemporaryFile('drive.zip');
    ExtractTemporaryFile('Launch.ps1');
    Params := '-NoLogo -NoProfile -NonInteractive -ExecutionPolicy Bypass -File "' + ExpandConstant('{tmp}\Launch.ps1') + '" -Role {#Role}';
    if VerifyOnly then Params := Params + ' -VerifyOnly' else PrepareFields;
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
    WizardForm.FinishedLabel.Caption := 'The VM is powered off. Install Windows on the 80 GiB system disk. Prepare the separate data volume, install Node.js 24, and run this installer in the guest.'
  else WizardForm.FinishedLabel.Caption := 'Review the configuration and tunnel route before starting SmartDrive. Open the management shortcut as an administrator and verify employee access before enrollment.';
#else
  WizardForm.FinishedLabel.Caption := 'Open SmartDrive Files for the mapped drive or SmartDrive Web for remote store copies and previews.';
#endif
end;
