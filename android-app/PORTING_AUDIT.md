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
| intelligence | NativeScreenPerceptionEngine, MirageVisionEngine, Accessibility control, app memory/RAG | Unified cross-service identity/context graph and the full MobileCLIP prototype classifier are not yet native Android modules. |
| routing | JarvisProviderClient, OmniRoute complex reasoning, Groq native tool execution, NativeDiscussionEngine and its model registry | The Termux-only local FastToolRouter and server-side model-pool process are not transplanted. |
| osint | NativeOsintEngine: public DNS/RDAP for domains and public IPs, plus NVD CVE search | Person/phone/username lookup, account discovery, and private-network scanning are deliberately excluded. |
| workers | WorkManager overnight research and durable scheduled-action workers | The continuous DigitalLifeWorker email polling loop is not enabled; email remains connector-driven and user-invoked. |
| workspace | Existing Android HUD, console, and optional floating assistant bubble | The six-window desktop browser workspace is a Termux/web development surface, not a native Android feature. |
| skills | NativeSkillEngine loads bundled API/interface design, device-report, and UI/UX skills as inert guidance text | No arbitrary skill scripts execute; remote skill installation is not enabled in the APK. |
| social | Native read-only social review tools over the official GitHub, Reddit, YouTube, Meta, and LinkedIn connectors | No automatic posting/liking/following; Instagram-specific feed access is not part of the current Android connector set. |
| tools | Native FastAgent tool schemas and Kotlin implementations, including contacts, OSINT, skills, search, and social review | The generic Termux MCP stdio client is not transplanted because it depends on external server processes and packages. |
| search | NativeWebSearchEngine (DuckDuckGo, Bing RSS, Wikipedia, GitHub, Reddit), web fetch, bounded multi-query deep_search, overnight research | Tor transport and persistent cross-session search cache are not yet implemented in Android. |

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
