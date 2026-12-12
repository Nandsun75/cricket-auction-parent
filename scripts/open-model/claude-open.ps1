<#
Runs a CricketAuction agent (default: functional-tester) on an open-weight model through OpenRouter.

  powershell -File scripts/open-model/claude-open.ps1                      # interactive tester session
  powershell -File scripts/open-model/claude-open.ps1 -Agent functional-tester -Model deepseek/deepseek-v4-flash

Needs the user environment variable OPENROUTER_API_KEY (setx). The key is read at run time and never written anywhere.
The claude.ai connectors (Notion) do not load with a third-party endpoint, so Notion's own MCP server is added
through notion-mcp.json; authenticate it once with /mcp in the first interactive session.
The guard hook still applies: the session runs as the named agent (agent_type is set).
#>
param(
    [string]$Agent = "functional-tester",
    [string]$Model = "z-ai/glm-5.3",
    [string]$FastModel = "deepseek/deepseek-v4-flash",
    [int]$MaxOutputTokens = 16000,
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
claude --agent $Agent --mcp-config $mcp @Rest
