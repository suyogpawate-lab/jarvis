#!/usr/bin/env python3
"""Build the self-contained JARVIS Python runtime without flattening module globals.

The generated jarvis.py embeds the application modules and exposes a real
PEP-451 importer, preserving package namespaces and ordinary Python imports.
Model files, native executables, databases, credentials, and user data remain
external and are never bundled into this source file.
"""
from __future__ import annotations

import ast
import os
from pathlib import Path

ROOT = Path(__file__).resolve().parent
OUTPUT_PY = ROOT / "jarvis.py"
SKIP_PARTS = {
    ".git", ".venv", "venv", "__pycache__", ".pytest_cache",
    "node_modules", "tests", "dist", "build",
}
SKIP_ROOT_FILES = {"jarvis.py", "build_monolith.py", "conftest.py"}


def module_name(relative_path: str) -> str:
    parts = relative_path.replace("\\", "/").split("/")
    filename = parts.pop()
    stem = filename[:-3]
    if stem != "__init__":
        parts.append(stem)
    return ".".join(part.replace("-", "_") for part in parts if part)


def export_names(source: str) -> set[str]:
    try:
        tree = ast.parse(source)
    except SyntaxError as exc:
        raise SyntaxError(f"Cannot embed invalid Python source: {exc}") from exc
    names: set[str] = set()
    for node in tree.body:
        if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
            names.add(node.name)
        elif isinstance(node, (ast.Assign, ast.AnnAssign, ast.NamedExpr)):
            targets = node.targets if isinstance(node, ast.Assign) else [node.target]
            for target in targets:
                for item in ast.walk(target):
                    if isinstance(item, ast.Name):
                        names.add(item.id)
        elif isinstance(node, (ast.Import, ast.ImportFrom)):
            for alias in node.names:
                names.add(alias.asname or alias.name.split(".")[0])
    return names


def collect_sources():
    entries = {}
    exports = {}
    for current, dirs, files in os.walk(ROOT):
        rel_dir = Path(current).relative_to(ROOT)
        dirs[:] = sorted(
            name for name in dirs
            if name not in SKIP_PARTS and not name.startswith(".")
        )
        for filename in sorted(files):
            if not filename.endswith(".py"):
                continue
            rel = (rel_dir / filename).as_posix()
            if rel in SKIP_ROOT_FILES or rel == "__init__.py":
                continue
            name = module_name(rel)
            if not name:
                continue
            source = (ROOT / rel).read_text(encoding="utf-8")
            is_package = filename == "__init__.py"
            if name in entries:
                raise RuntimeError(f"Duplicate embedded Python module name: {name}")
            entries[name] = (rel, is_package, source)
            for symbol in export_names(source):
                exports.setdefault(symbol, name)

    packages = set()
    for name in entries:
        parts = name.split(".")
        for index in range(1, len(parts)):
            packages.add(".".join(parts[:index]))
    return entries, packages, exports


def build_monolith():
    entries, packages, exports = collect_sources()
    lines = [
        "#!/usr/bin/env python3",
        '"""JARVIS single-file Python application runtime.',
        "",
        "Application modules are embedded and imported with normal module",
        "namespaces. External voice/vision models and persistent user data",
        "remain outside this file.",
        '"""',
        "from __future__ import annotations",
        "",
        "import importlib",
        "import importlib.abc",
        "import importlib.util",
        "import os",
        "import sys",
        "from pathlib import Path",
        "",
        "ROOT = Path(__file__).resolve().parent",
        "if str(ROOT) not in sys.path:",
        "    sys.path.insert(0, str(ROOT))",
        "sys.modules.setdefault('jarvis', sys.modules[__name__])",
        "",
        "_EMBEDDED_SOURCES = {",
    ]
    for name in sorted(entries):
        rel, is_package, source = entries[name]
        lines.append(f"    {name!r}: ({rel!r}, {is_package!r}, {source!r}),")
    lines.extend(["}", "", "_EMBEDDED_PACKAGES = {"])
    for name in sorted(packages):
        lines.append(f"    {name!r},")
    lines.extend(["}", "", "_EMBEDDED_EXPORTS = {"])
    for symbol in sorted(exports):
        lines.append(f"    {symbol!r}: {exports[symbol]!r},")
    lines.extend([
        "}",
        "",
        "class _EmbeddedModuleFinder(importlib.abc.MetaPathFinder, importlib.abc.Loader):",
        "    def get_filename(self, fullname):",
        "        entry = _EMBEDDED_SOURCES.get(fullname)",
        "        if entry is not None:",
        "            return str(ROOT / entry[0])",
        "        return str(ROOT.joinpath(*fullname.split('.'), '__init__.py'))",
        "",
        "    def find_spec(self, fullname, path=None, target=None):",
        "        if fullname in _EMBEDDED_SOURCES:",
        "            is_package = _EMBEDDED_SOURCES[fullname][1]",
        "            return importlib.util.spec_from_loader(fullname, self, is_package=is_package)",
        "        if fullname in _EMBEDDED_PACKAGES:",
        "            return importlib.util.spec_from_loader(fullname, self, is_package=True)",
        "        return None",
        "",
        "    def exec_module(self, module):",
        "        fullname = module.__spec__.name",
        "        entry = _EMBEDDED_SOURCES.get(fullname)",
        "        if entry is None:",
        "            package_path = ROOT.joinpath(*fullname.split('.'))",
        "            module.__path__ = [str(package_path)]",
        "            module.__package__ = fullname",
        "            return",
        "        relative_path, is_package, source = entry",
        "        source_path = ROOT / relative_path",
        "        module.__file__ = str(source_path)",
        "        module.__package__ = fullname if is_package else fullname.rpartition('.')[0]",
        "        if is_package:",
        "            module.__path__ = [str(source_path.parent)]",
        "        code = compile(source, str(source_path), 'exec', dont_inherit=True)",
        "        exec(code, module.__dict__)",
        "",
        "_EMBEDDED_FINDER = _EmbeddedModuleFinder()",
        "sys.meta_path.insert(0, _EMBEDDED_FINDER)",
        "",
        "def __getattr__(name):",
        "    target = _EMBEDDED_EXPORTS.get(name)",
        "    if target is None:",
        "        raise AttributeError(f'module {__name__!r} has no attribute {name!r}')",
        "    value = getattr(importlib.import_module(target), name)",
        "    globals()[name] = value",
        "    return value",
        "",
        "def __dir__():",
        "    return sorted(set(globals()) | set(_EMBEDDED_EXPORTS))",
        "",
        "def ensure_server(timeout=5.0):",
        "    from voice.phonon_tts import ensure_server as _ensure_server",
        "    return _ensure_server(timeout)",
        "",
        "def warmup():",
        "    from voice.phonon_tts import warmup as _warmup",
        "    return _warmup()",
        "",
        "def load_env(*args, **kwargs):",
        "    from jarvis_env import load_env as _load_env",
        "    return _load_env(*args, **kwargs)",
        "",
        "def _run_embedded_module(name):",
        "    entry = _EMBEDDED_SOURCES.get(name)",
        "    relative_path = entry[0] if entry is not None else name.replace('.', '/') + '.py'",
        "    arguments = sys.argv[3:]",
        "    sys.argv = [str(ROOT / relative_path), *arguments]",
        "    module = importlib.import_module(name)",
        "    entry = getattr(module, 'main', None)",
        "    if callable(entry):",
        "        entry()",
        "",
        "def main():",
        "    if len(sys.argv) >= 3 and sys.argv[1] == '--embedded-module':",
        "        _run_embedded_module(sys.argv[2])",
        "    else:",
        "        _run_embedded_module('jarvis_cli')",
        "",
        "if __name__ == '__main__':",
        "    main()",
        "",
    ])
    content = "\n".join(lines)
    OUTPUT_PY.write_text(content, encoding="utf-8")
    print(
        f"Generated {OUTPUT_PY.name}: {len(content)} characters, "
        f"{len(entries)} embedded modules, {len(exports)} exported names."
    )


if __name__ == "__main__":
    build_monolith()
