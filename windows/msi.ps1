param([Parameter(Mandatory = $true)][string]$Msi)
$ErrorActionPreference = 'Stop'
function Call($target, $method, $arguments) { $target.GetType().InvokeMember($method, 'InvokeMethod', $null, $target, $arguments) }
$installer = New-Object -ComObject WindowsInstaller.Installer
$db = Call $installer 'OpenDatabase' @((Resolve-Path $Msi).Path, 1)
foreach ($sql in @(
    "DELETE FROM InstallUISequence WHERE Action='JpFindRelatedProducts'",
    "DELETE FROM InstallExecuteSequence WHERE Action='JpFindRelatedProducts'",
    "DELETE FROM ControlEvent WHERE Event='DoAction' AND (Argument='JpCheckInstallDir' OR Argument='WixUIValidatePath')",
    "DELETE FROM CustomAction WHERE Source='JpCaDll'",
    "DELETE FROM Binary WHERE Name='JpCaDll'",
    "INSERT INTO Property (Property, Value) VALUES ('WIXUI_DONTVALIDATEPATH', '1')",
    "UPDATE InstallExecuteSequence SET Condition='REMOVE~=""ALL""' WHERE Action='WixRemoveFoldersEx'"
)) {
    $view = Call $db 'OpenView' @($sql)
    Call $view 'Execute' $null | Out-Null
    Call $view 'Close' $null | Out-Null
}
Call $db 'Commit' $null | Out-Null
