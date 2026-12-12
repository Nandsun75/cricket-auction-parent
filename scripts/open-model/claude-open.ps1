<#
Runs a CricketAuction agent (default: functional-tester) on an open-weight model through OpenRouter.

  powershell -ExecutionPolicy Bypass -File scripts/open-model/claude-open.ps1                  # tester session
  powershell -ExecutionPolicy Bypass -File scripts/open-model/claude-open.ps1 -Agent developer -Ponytail
  powershell -ExecutionPolicy Bypass -File scripts/open-model/claude-open.ps1 -Model deepseek/deepseek-v4-flash

Needs the user environment variable OPENROUTER_API_KEY (setx). The key is read at run time and never written anywhere.
The claude.ai connectors (Notion) do not load with a third-party endpoint, so Notion's own MCP server is added
through notion-mcp.json; authenticate it once with /mcp in the first interactive session.
The guard hook still applies: the session runs as the named agent (agent_type is set).
-Ponytail loads the third-party ponytail plugin (github.com/DietrichGebert/ponytail, reviewed 2026-12-12 at 4b36f09)
for this session only, from -PonytailDir (cloned outside the repo). Project rules still win over it.
#>
param(
    [string]$Agent = "functional-tester",
    [string]$Model = "z-ai/glm-5.3",
    [string]$FastModel = "deepseek/deepseek-v4-flash",
    [int]$MaxOutputTokens = 16000,
    [switch]$Ponytail,
    [string]$PonytailDir = (Join-Path $env:USERPROFILE ".claude\third-party\ponytail"),
    [Parameter(ValueFromRemainingArguments = $true)] [string[]]$Rest
)
$key = [Environment]::GetEnvironmentVariable('OPENROUTER_API_KEY', 'User')
if (-not $key) { Write-Error "OPENROUTER_API_KEY is not set (setx OPENROUTER_API_KEY <key>)"; exit 1 }

$env:ANTHROPIC_BASE_URL = "https://openrouter.ai/api"
$env:ANTHROPIC_AUTH_TOKEN = $key
$env:ANTHROPIC_API_KEY = ""
$env:ANTHROPIC_MODEL = $Model
$env:ANTHROPIC_DEFAULT_OPUS_MODEL = $Model
$env:ANTHROPIC_DEFAULT_SONNET_MODEL = $Model
$env:ANTHROPIC_DEFAULT_HAIKU_MODEL = $FastModel
$env:CLAUDE_CODE_MAX_OUTPUT_TOKENS = "$MaxOutputTokens"

$mcp = Join-Path $PSScriptRoot "notion-mcp.json"
$extra = @()
if ($Ponytail) {
    if (-not (Test-Path (Join-Path $PonytailDir ".claude-plugin\plugin.json"))) {
        Write-Error "ponytail not found in $PonytailDir (git clone https://github.com/DietrichGebert/ponytail.git `"$PonytailDir`")"; exit 1
    }
    $extra += @("--plugin-dir", $PonytailDir, "--append-system-prompt",
        "Project rules (CLAUDE.md, ADRs, your agent file, the Notion story) override the ponytail skill. Never skip a test the story or spring-tdd requires, and do not write 'shortcut:' comments in this repo.")
}
claude --mcp-config $mcp --agent $Agent @extra @Rest   # --agent ends the --mcp-config list
