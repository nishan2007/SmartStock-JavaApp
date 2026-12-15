{ Only installer-owned files go into the rollback folder. No profile or library traversal. }
var
  StudioPrevious: TStringList;
  StudioRoot, StudioBackup: String;
  StudioCommitted: Boolean;

function StudioSetAttributes(Name: String; Attributes: Cardinal): Boolean;
  external 'SetFileAttributesW@kernel32.dll stdcall';

procedure RemoveEmptyBackupParents(Saved: String);
var
  Folder: String;
begin
  Folder := ExtractFileDir(Saved);
  while Length(Folder) >= Length(StudioBackup) do begin
    if not RemoveDir(Folder) then Break;
    Folder := ExtractFileDir(Folder);
  end;
end;

procedure PreserveStudioFile(Relative: String);
var
  Source, Target: String;
begin
  Source := StudioRoot + Relative;
  if not FileExists(Source) then Exit;
  Target := StudioBackup + Relative;
  if not ForceDirectories(ExtractFileDir(Target)) then
    RaiseException('Cannot create the SmartStudio rollback directory.');
  StudioPrevious.Add(Relative);
  if not RenameFile(Source, Target) then begin
    StudioPrevious.Delete(StudioPrevious.Count - 1);
    RemoveEmptyBackupParents(Target);
    RaiseException('Close SmartStudio and retry. Setup could not preserve ' + Source);
  end;
end;

procedure PreserveOldJars(Folder, Prefix: String);
var
  Item: TFindRec;
  Version: String;
  Index: Integer;
  Valid: Boolean;
  Matches: TStringList;
begin
  Matches := TStringList.Create;
  try
    if FindFirst(StudioRoot + Folder + Prefix + '*.jar', Item) then
      try
        repeat
          Version := Copy(Item.Name, Length(Prefix) + 1, Length(Item.Name) - Length(Prefix) - 4);
          Valid := Length(Version) > 0;
          for Index := 1 to Length(Version) do
            if Pos(Version[Index], '0123456789.') = 0 then Valid := False;
          if Valid then Matches.Add(Folder + Item.Name);
        until not FindNext(Item);
      finally
        FindClose(Item);
      end;
    for Index := 0 to Matches.Count - 1 do PreserveStudioFile(Matches[Index]);
  finally
    Matches.Free;
  end;
end;

procedure PrepareStudioRollback;
var
  Payload: TArrayOfString;
  Index: Integer;
begin
  StudioRoot := AddBackslash(ExpandConstant('{app}'));
  if not DirExists(StudioRoot) then Exit;
  StudioBackup := StudioRoot + '.smartstudio-rollback\';
  try
    if DirExists(StudioBackup) then
      RaiseException('Check the previous interrupted installation in ' + StudioBackup);
    ExtractTemporaryFile('studio-payload.txt');
    if not LoadStringsFromFile(ExpandConstant('{tmp}\studio-payload.txt'), Payload) then
      RaiseException('Could not read the SmartStudio file list.');
    if not FileExists(StudioRoot + 'SmartStudio.exe') then begin
      for Index := 0 to GetArrayLength(Payload) - 1 do
        if FileExists(StudioRoot + Payload[Index]) then
          RaiseException('Choose a separate folder for SmartStudio. This folder contains conflicting files.');
      Exit;
    end;
    if not CreateDir(RemoveBackslash(StudioBackup)) then
      RaiseException('Cannot create the rollback directory. Check for a previous interrupted installation in ' + StudioBackup);
    StudioPrevious := TStringList.Create;
    for Index := 0 to GetArrayLength(Payload) - 1 do
      PreserveStudioFile(Payload[Index]);
    PreserveOldJars('app\', 'smartstudio-');
    PreserveOldJars('app\lib\', 'inventory-management-');
    Log('Preserved ' + IntToStr(StudioPrevious.Count) + ' SmartStudio files before installation.');
  except
    SuppressibleMsgBox(GetExceptionMessage, mbError, MB_OK, IDOK);
    Abort;
  end;
end;

procedure DeinitializeSetup;
var
  Index: Integer;
  Original, Saved: String;
  Failed: Boolean;
begin
  if StudioPrevious = nil then Exit;
  Failed := False;
  for Index := StudioPrevious.Count - 1 downto 0 do begin
    Original := StudioRoot + StudioPrevious[Index];
    Saved := StudioBackup + StudioPrevious[Index];
    if StudioCommitted then begin
      StudioSetAttributes(Saved, $80);
      if not DeleteFile(Saved) then Failed := True;
    end else begin
      if not ForceDirectories(ExtractFileDir(Original)) or not RenameFile(Saved, Original) then begin
        Log('Could not restore ' + Original + '. Preserved previous copy in ' + Saved);
        Failed := True;
      end;
    end;
    RemoveEmptyBackupParents(Saved);
  end;
  StudioPrevious.Free;
  if not RemoveDir(RemoveBackslash(StudioBackup)) or Failed then
    SuppressibleMsgBox('Check the preserved SmartStudio files in ' + StudioBackup, mbError, MB_OK, IDOK)
  else if not StudioCommitted then Log('Previous SmartStudio installation restored.');
end;
