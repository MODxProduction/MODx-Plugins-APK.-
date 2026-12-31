# Pella Dev

Android-first developer control center for Pella, built with Jetpack Compose and the official remote MCP endpoint.

## Implemented in this starter
- Welcome screen followed by an explicit Terms & Services consent screen.
- Pella-themed dark Android dashboard and bottom navigation.
- Multiple named Pella account profiles with instant switching.
- API-key authentication to `https://api.pella.app/mcp` using Bearer authorization.
- MCP initialize, session handling, `tools/list` and generic `tools/call`.
- Dynamic discovery of the actions exposed by the connected Pella account.
- Server list refresh and dynamic tool runner.
- File workspace with server ID + path, list files, read file, edit plain-text content, save files and deploy.
- Encrypted local account/key storage with AndroidX Security Crypto.
- GitHub Actions debug APK build workflow.

## Build
Requires JDK 17, Android SDK 35 and Gradle 8.9:
```bash
gradle test
gradle assembleDebug
```

## Connect Pella
Create a scoped API key in Pella Settings. In Pella Dev, open **Settings & MCP → Add account**. Add one profile per Pella account and switch between them using the account selector. Keys are stored encrypted on-device and sent only to Pella's official MCP endpoint.

## Current limitations / next milestones
- API-key MCP authentication is implemented. OAuth browser authorization is not yet implemented.
- The file editor currently uses a monospace plain-text editing surface. Syntax highlighting, multi-tab editing, diff/undo history, integrated terminal and richer file-tree navigation are planned.
- Available actions depend on the tools and permissions exposed by the connected MCP account.
- Pella MCP does not expose server deletion or environment-variable values. File deletion is available only when the connected MCP server exposes the corresponding tool.
- The app does not silently retry write operations. Review file changes before saving or deploying.

## Security
Use a least-privilege key, never share it, and revoke it in Pella Settings if exposed.
