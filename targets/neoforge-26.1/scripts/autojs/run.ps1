param(
    [ValidateSet("all","multiplayer","recovery","character")][string]$Suite = "all",
    [string]$Mob,
    [switch]$FailedOnly,
    [int]$Seed = 1953
)
$ErrorActionPreference = "Stop"
if (-not $env:JAVA_HOME -and (Test-Path "$HOME/.jdks/openjdk-25.0.2/bin/java.exe")) {
    $env:JAVA_HOME = "$HOME/.jdks/openjdk-25.0.2"
}
$arguments = @("-B", "$PSScriptRoot/runner/launch.py", "--suite", $Suite, "--seed", "$Seed")
if ($Mob) { $arguments += @("--mob", $Mob) }
if ($FailedOnly) { $arguments += "--failed-only" }
& python @arguments
exit $LASTEXITCODE
