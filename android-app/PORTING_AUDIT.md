# Termux core → standalone Android capability audit

Reviewed the 80 source files in the requested Termux directories: agents (10),
automation (20), intelligence (9), routing (5), osint (11), workers (2),
workspace (4), skills (4), social (3), tools (5), and search (7).

The Android app is a native Kotlin/Android implementation. Python modules are
not copied into the APK as executable Python and no Termux dependency is added.

| Termux area | Existing/native Android implementation | Integration boundary |
|---|---|---|
| agents | NativeFastAgent (Groq tool execution), NativeAgentTaskEngine (persisted plans/approvals), NativeDiscussionEngine (OmniRoute discussion) | The general Termux AutonomousAgent and shell-based agent runtime are not copied. |
| automation | AndroidAutomationExecutor, native task approvals, NativeOvernightResearchWorker, WorkManager-backed NativeScheduledAutomationWorker | Termux shell jobs, arbitrary command execution, and always-running autonomy loops are not exposed in the Android app. |
| intelligence | NativeScreenPerceptionEngine, MirageVisionEngine, Accessibility control, app memory/RAG, and a local Keystore-encrypted identity/context graph populated only from user-authorized account labels and context | The graph does not discover identities or infer links across services; the full MobileCLIP prototype classifier remains outstanding. |
| routing | JarvisProviderClient, OmniRoute complex reasoning, Groq native tool execution, NativeDiscussionEngine and its model registry | The Termux-only local FastToolRouter and server-side model-pool process are not transplanted. |
| osint | NativeOsintEngine: public DNS/RDAP for domains and public IPs, plus NVD CVE search | Person/phone/username lookup, account discovery, and private-network scanning are deliberately excluded. |
| workers | WorkManager overnight research, durable scheduled actions, and opt-in Gmail unread notifications using a periodic worker | Gmail checks run no more often than every 15 minutes when Android schedules them; they are not continuous, are network-constrained, and use read-only inbox access. |
| workspace | Existing Android HUD, console, and optional floating assistant bubble | The six-window desktop browser workspace is a web/desktop development feature; Android retains its HUD, console, and floating assistant. |
| skills | NativeSkillEngine loads bundled guidance; NativeSkillWorkflowEngine runs bounded JSON workflows with read-only web search, Local RAG search, social review, and device diagnostics | No arbitrary code, shell, loops, direct file access, arbitrary URLs, or write actions are supported by the workflow interpreter. |
| social | Native read-only social review tools over the official GitHub, Reddit, YouTube, Meta, and LinkedIn connectors | No automatic posting/liking/following; Instagram-specific feed access is not part of the current Android connector set. |
| tools | Native FastAgent tool schemas and Kotlin implementations, plus NativeMcpHttpClient for explicitly registered remote MCP Streamable-HTTP servers | HTTPS public-host endpoints only; no stdio transport, local server process, shell, or arbitrary process execution. The current client does not implement OAuth or SSE response streaming. |
| search | NativeWebSearchEngine (DuckDuckGo, Bing RSS, Wikipedia, GitHub, Reddit), web fetch, bounded deep_search, overnight research, six-hour persistent result cache, and optional local Tor SOCKS transport for search/fetch | Tor requires a local proxy such as Orbot (default 127.0.0.1:9050); it affects only web research, not other app traffic. |

## Newly integrated native boundaries (12 December 2026)

- **Identity/context graph:** stores only account labels and context explicitly supplied by the owner. The graph is encrypted with Android Keystore AES-GCM, stays on-device, and stores no connector credentials. It does not perform cross-platform account discovery or investigate other people.
- **MCP:** remote public-HTTPS Streamable-HTTP only. Server registration is explicit; redirects, private/local IP targets, nonstandard ports, and response bodies over 512 KB are rejected. Stdio/local-process MCP servers, OAuth, and SSE response streaming are not implemented.
- **Gmail Digital Life checks:** opt-in WorkManager periodic unread checks, minimum 15-minute interval, network constraint, and private notifications. Gmail access is read-only; messages are not marked read. Android Doze and OEM battery policies can delay execution.
- **Dynamic skills:** a non-Turing-complete JSON workflow format, limited to eight read-only steps. It is not arbitrary Python/JavaScript or shell execution.
- **Search cache and Tor:** search results are cached locally for six hours (maximum 40 query entries). Optional Tor SOCKS routing applies only to web search/fetch and requires a local Tor proxy such as Orbot. It is off by default.
- **Workspace:** no six-window desktop workspace is copied into Android; the native HUD and floating assistant remain the Android workspace.

## Calling contacts

The call_contact tool and direct call/dial/phone <name> commands resolve against
Android Contacts using ContactsContract. Contacts permission is requested only
when needed. A single unique match opens the Android dialer; ambiguous matches
ask which saved contact was intended. If a number was explicitly saved in JARVIS
memory, that fact is a fallback. Numbers read from the Android address book are
not copied into JARVIS preferences. The user still confirms the actual call in
the system dialer.

## Routing contract

Complex reasoning, architecture, task planning, and multi-agent discussions
remain on OmniRoute. Groq performs native tool execution. Provider failure is
reported rather than silently substituting a different reasoning provider.
