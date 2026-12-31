# Pella Dev

Android-first developer control center for Pella, built with Jetpack Compose and the official remote MCP endpoint.

## Current build
- Welcome / terms entry screen and premium dark dashboard.
- Multiple named Pella account profiles with instant switching.
- API-key authentication to `https://api.pella.app/mcp` using Bearer authorization.
- MCP initialize, session handling, `tools/list` and generic `tools/call`.
- Server list refresh and dynamic MCP tool console.
- Encrypted local account/key storage with AndroidX Security Crypto.
- GitHub Actions debug APK build workflow.

## Build
Requires JDK 17, Android SDK 35 and Gradle 8.9:
```bash
gradle assembleDebug
gradle test
```

## Connect Pella
Create a scoped API key in Pella Settings. In Pella Dev, open **Settings & MCP → Add account**. Add one profile per Pella account and switch between them using the account selector. Keys are stored encrypted on-device and sent only to Pella's official MCP endpoint.

## Roadmap / current limits
- API-key MCP authentication is implemented. OAuth browser authorization is not yet implemented.
- Available actions are discovered from the connected MCP server at runtime.
- Pella MCP exposes a permission-limited toolset; server deletion and environment-variable values are not exposed through MCP.
- The editor tab currently provides a dynamic MCP tool console. Dedicated file explorer/editor, syntax highlighting, diff, save/revert, terminal and deployment workflow are next milestones.
- Write actions should be reviewed carefully; the app does not silently retry destructive operations.

## Security
Use a least-privilege key, never share it, and revoke it in Pella Settings if exposed.
