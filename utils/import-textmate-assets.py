#!/usr/bin/env python3
"""Import curated TextMate grammars and themes from shikijs/textmate-grammars-themes.

Usage: utils/import-textmate-assets.py [--grammars-tgz PATH] [--themes-tgz PATH]
"""
import argparse
import io
import json
import shutil
import tarfile
import urllib.request
from pathlib import Path

GRAMMARS_URL = "https://registry.npmjs.org/tm-grammars/-/tm-grammars-1.34.8.tgz"
THEMES_URL = "https://registry.npmjs.org/tm-themes/-/tm-themes-1.12.13.tgz"
THEMES = ("github-light-default", "github-dark-default")

# (id, display_name, hidden, extensions, filenames, shebangs)
LANGUAGES = [
    # Systems / Native / Mobile
    ("c", "C", False, ("c",), (), ()),
    ("cpp", "C++", False, ("cpp", "cc", "cxx", "h", "hh", "hpp", "hxx", "ino"), (), ()),
    ("csharp", "C#", False, ("cs", "csx"), (), ()),
    ("go", "Go", False, ("go",), (), ()),
    ("java", "Java", False, ("java",), (), ()),
    ("kotlin", "Kotlin", False, ("kt", "kts", "gradle.kts"), (), ()),
    ("objective-c", "Objective-C", False, ("m",), (), ()),
    ("objective-cpp", "Objective-C++", False, ("mm",), (), ()),
    ("rust", "Rust", False, ("rs",), (), ()),
    ("swift", "Swift", False, ("swift",), (), ("swift",)),
    ("dart", "Dart", False, ("dart",), (), ("dart",)),
    ("zig", "Zig", False, ("zig",), (), ()),
    ("asm", "Assembly", False, ("asm", "s", "nasm"), (), ()),
    ("wasm", "WebAssembly", False, ("wat", "wast"), (), ()),
    ("glsl", "GLSL", False, ("glsl", "vert", "frag", "geom", "comp"), (), ()),
    ("wgsl", "WGSL", False, ("wgsl",), (), ()),
    # Web / Frontend
    ("html", "HTML", False, ("html", "htm", "xhtml"), (), ()),
    ("html-derivative", "HTML (Derivative)", True, (), (), ()),
    ("css", "CSS", False, ("css",), (), ()),
    ("scss", "SCSS", False, ("scss",), (), ()),
    ("sass", "Sass", False, ("sass",), (), ()),
    ("less", "Less", False, ("less",), (), ()),
    ("postcss", "PostCSS", False, ("pcss", "postcss"), (), ()),
    ("stylus", "Stylus", False, ("styl",), (), ()),
    ("javascript", "JavaScript", False, ("js", "mjs", "cjs"), (), ("node", "nodejs", "deno", "bun")),
    ("typescript", "TypeScript", False, ("ts", "mts", "cts", "d.ts"), (), ("ts-node", "tsx")),
    ("jsx", "JSX", False, ("jsx",), (), ()),
    ("tsx", "TSX", False, ("tsx",), (), ()),
    ("vue", "Vue", False, ("vue",), (), ()),
    ("svelte", "Svelte", False, ("svelte",), (), ()),
    ("astro", "Astro", False, ("astro",), (), ()),
    ("handlebars", "Handlebars", False, ("hbs", "handlebars"), (), ()),
    ("pug", "Pug", False, ("pug", "jade"), (), ()),
    ("twig", "Twig", False, ("twig",), (), ()),
    ("jinja", "Jinja", False, ("j2", "jinja", "jinja2"), (), ()),
    ("jinja-html", "Jinja HTML", True, (), (), ()),
    ("coffee", "CoffeeScript", False, ("coffee",), (), ("coffee",)),
    # Scripting / Backend / Functional
    (
        "python",
        "Python",
        False,
        ("py", "pyw", "pyi", "pyx", "wsgi", "bzl", "star"),
        ("build", "build.bazel", "workspace", "sconstruct", "sconscript"),
        ("python", "python2", "python3", "pypy", "pypy3"),
    ),
    (
        "ruby",
        "Ruby",
        False,
        ("rb", "rake", "gemspec"),
        ("gemfile", "rakefile", "vagrantfile", "podfile", "fastfile", "brewfile"),
        ("ruby",),
    ),
    ("php", "PHP", False, ("php", "phtml"), (), ("php",)),
    ("perl", "Perl", False, ("pl", "pm", "t"), (), ("perl",)),
    ("lua", "Lua", False, ("lua",), (), ("lua", "luajit")),
    (
        "shellscript",
        "Shell",
        False,
        ("sh", "bash", "zsh", "ksh", "ash", "dash", "csh"),
        (
            ".bashrc",
            ".bash_profile",
            ".bash_aliases",
            ".bash_logout",
            ".profile",
            ".zshrc",
            ".zprofile",
            ".zshenv",
            ".zlogin",
            "pkgbuild",
            "apkbuild",
        ),
        ("sh", "bash", "zsh", "dash", "ash", "ksh"),
    ),
    ("fish", "Fish", False, ("fish",), (), ("fish",)),
    ("nushell", "Nushell", False, ("nu",), (), ("nu",)),
    ("powershell", "PowerShell", False, ("ps1", "psm1", "psd1"), (), ("pwsh", "powershell")),
    ("bat", "Batch", False, ("bat", "cmd"), (), ()),
    ("groovy", "Groovy", False, ("groovy", "gvy", "gradle"), (), ("groovy",)),
    ("scala", "Scala", False, ("scala", "sc", "sbt"), (), ("scala",)),
    ("clojure", "Clojure", False, ("clj", "cljs", "cljc", "edn"), (), ()),
    ("elixir", "Elixir", False, ("ex", "exs"), (), ("elixir",)),
    ("erlang", "Erlang", False, ("erl", "hrl"), (), ("escript",)),
    ("haskell", "Haskell", False, ("hs", "lhs"), (), ("runhaskell", "runghc")),
    ("ocaml", "OCaml", False, ("ml", "mli"), (), ("ocaml",)),
    ("fsharp", "F#", False, ("fs", "fsi", "fsx"), (), ()),
    ("julia", "Julia", False, ("jl",), (), ("julia",)),
    ("r", "R", False, ("r",), (), ("rscript",)),
    ("awk", "AWK", False, ("awk",), (), ("awk", "gawk")),
    ("tcl", "Tcl", False, ("tcl",), (), ("tclsh", "wish")),
    ("viml", "Vim Script", False, ("vim", "vimrc"), (".vimrc",), ()),
    ("nix", "Nix", False, ("nix",), (), ()),
    ("solidity", "Solidity", False, ("sol",), (), ()),
    ("gdscript", "GDScript", False, ("gd",), (), ()),
    # Data / Config / DevOps
    (
        "json",
        "JSON",
        False,
        ("json", "arb", "webmanifest"),
        (".babelrc", ".eslintrc", ".prettierrc", "composer.lock"),
        (),
    ),
    ("jsonc", "JSONC", False, ("jsonc",), ("tsconfig.json", "jsconfig.json"), ()),
    ("json5", "JSON5", False, ("json5",), (), ()),
    ("jsonl", "JSON Lines", False, ("jsonl", "ndjson"), (), ()),
    ("yaml", "YAML", False, ("yaml", "yml"), (), ()),
    ("toml", "TOML", False, ("toml",), ("cargo.lock", "pipfile", "poetry.lock"), ()),
    (
        "xml",
        "XML",
        False,
        ("xml", "svg", "plist", "xsd", "wsdl", "xaml", "axml", "csproj", "vbproj", "fsproj", "props", "targets", "iml"),
        (),
        (),
    ),
    ("xsl", "XSLT", False, ("xsl", "xslt"), (), ()),
    (
        "ini",
        "INI / Config",
        False,
        ("ini", "cfg", "conf", "properties", "prop", "rc", "cnf"),
        (".editorconfig", ".gitconfig", ".gitmodules", ".npmrc", ".gitignore", ".dockerignore", ".npmignore"),
        (),
    ),
    ("dotenv", "dotenv", False, ("env",), (".env",), ()),
    ("csv", "CSV", False, ("csv",), (), ()),
    ("tsv", "TSV", False, ("tsv",), (), ()),
    ("kdl", "KDL", False, ("kdl",), (), ()),
    ("ron", "RON", False, ("ron",), (), ()),
    ("hcl", "HCL", False, ("hcl",), (), ()),
    ("terraform", "Terraform", False, ("tf", "tfvars"), (), ()),
    ("docker", "Dockerfile", False, ("dockerfile",), ("dockerfile", "containerfile"), ()),
    ("make", "Makefile", False, ("mk", "mak"), ("makefile", "gnumakefile"), ("make",)),
    ("cmake", "CMake", False, ("cmake",), ("cmakelists.txt",), ()),
    ("nginx", "Nginx", False, ("nginx",), ("nginx.conf",), ()),
    ("apache", "Apache Conf", False, ("htaccess",), (".htaccess", "httpd.conf"), ()),
    ("ssh-config", "SSH Config", False, (), ("ssh_config", "sshd_config"), ()),
    (
        "systemd",
        "systemd",
        False,
        ("service", "socket", "timer", "target", "mount", "automount", "swap", "path", "slice", "scope"),
        (),
        (),
    ),
    ("desktop", "Desktop Entry", False, ("desktop",), (), ()),
    ("reg", "Windows Registry", False, ("reg",), (), ()),
    ("codeowners", "CODEOWNERS", False, (), ("codeowners",), ()),
    ("http", "HTTP", False, ("http", "rest"), (), ()),
    # Query / Docs / Diff / Logs / Misc
    ("sql", "SQL", False, ("sql",), (), ()),
    ("graphql", "GraphQL", False, ("graphql", "gql"), (), ()),
    ("proto", "Protocol Buffers", False, ("proto",), (), ()),
    ("prisma", "Prisma", False, ("prisma",), (), ()),
    ("markdown", "Markdown", False, ("md", "markdown", "mkd", "mdown"), (), ()),
    ("mdx", "MDX", False, ("mdx",), (), ()),
    ("latex", "LaTeX", False, ("tex", "sty", "cls", "ltx"), (), ()),
    ("tex", "TeX", True, (), (), ()),
    ("bibtex", "BibTeX", False, ("bib",), (), ()),
    ("rst", "reStructuredText", False, ("rst",), (), ()),
    ("asciidoc", "AsciiDoc", False, ("adoc", "asciidoc"), (), ()),
    ("diff", "Diff", False, ("diff", "patch"), (), ()),
    ("log", "Log", False, ("log",), (), ()),
    ("regexp", "RegExp", True, (), (), ()),
    ("git-commit", "Git Commit", False, (), ("commit_editmsg", "merge_msg"), ()),
    ("git-rebase", "Git Rebase", False, (), ("git-rebase-todo",), ()),
    ("mermaid", "Mermaid", False, ("mmd", "mermaid"), (), ()),
    ("typst", "Typst", False, ("typ",), (), ()),
]


def open_tarball(local_path: str | None, url: str) -> tarfile.TarFile:
    if local_path:
        return tarfile.open(local_path, mode="r:gz")
    data = urllib.request.urlopen(url).read()
    return tarfile.open(fileobj=io.BytesIO(data), mode="r:gz")


def sanitize_grammar(lang_id: str, obj: dict) -> None:
    """Fix known upstream grammar typos that break tm4e's RawCaptures cast."""
    if lang_id == "xml":
        # Upstream xml.tmLanguage nests "end" and "name" inside "captures" on the <%-- comment rule.
        comment_patterns = obj.get("repository", {}).get("comments", {}).get("patterns", [])
        if comment_patterns:
            rule = comment_patterns[0]
            captures = rule.get("captures")
            if isinstance(captures, dict) and "end" in captures and "name" in captures:
                rule.setdefault("end", captures.pop("end"))
                rule.setdefault("name", captures.pop("name"))

    def check_captures(node, path: str = "") -> None:
        if isinstance(node, dict):
            for key in ("captures", "beginCaptures", "endCaptures", "whileCaptures"):
                val = node.get(key)
                if isinstance(val, dict):
                    for ck, cv in val.items():
                        assert isinstance(cv, dict), (
                            f"Non-object capture in {lang_id} at {path}.{key}.{ck}: {cv!r}"
                        )
            for k, v in node.items():
                if k not in ("captures", "beginCaptures", "endCaptures", "whileCaptures"):
                    check_captures(v, f"{path}.{k}")
        elif isinstance(node, list):
            for i, v in enumerate(node):
                check_captures(v, f"{path}[{i}]")

    check_captures(obj)


def minify_json(obj) -> str:
    return json.dumps(obj, separators=(",", ":"), ensure_ascii=False)


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--grammars-tgz", help="Local path to tm-grammars tarball")
    parser.add_argument("--themes-tgz", help="Local path to tm-themes tarball")
    args = parser.parse_args()

    output = Path(__file__).parent.parent / "app/src/main/assets/textmate"
    grammars_out = output / "grammars"
    themes_out = output / "themes"

    seen_ids: set[str] = set()
    seen_scopes: set[str] = set()
    seen_exts: set[str] = set()
    seen_filenames: set[str] = set()
    seen_shebangs: set[str] = set()

    for lang_id, _display, _hidden, exts, filenames, shebangs in LANGUAGES:
        assert lang_id not in seen_ids, f"Duplicate language id: {lang_id}"
        seen_ids.add(lang_id)
        for ext in exts:
            ext_l = ext.lower()
            assert ext_l not in seen_exts, f"Duplicate extension '{ext_l}' in {lang_id}"
            seen_exts.add(ext_l)
        for fn in filenames:
            fn_l = fn.lower()
            assert fn_l not in seen_filenames, f"Duplicate filename '{fn_l}' in {lang_id}"
            seen_filenames.add(fn_l)
        for sb in shebangs:
            sb_l = sb.lower()
            assert sb_l not in seen_shebangs, f"Duplicate shebang '{sb_l}' in {lang_id}"
            seen_shebangs.add(sb_l)

    shutil.rmtree(output, ignore_errors=True)
    grammars_out.mkdir(parents=True)
    themes_out.mkdir(parents=True)

    index_lines: list[str] = []
    with open_tarball(args.grammars_tgz, GRAMMARS_URL) as tf:
        members = {m.name: m for m in tf.getmembers()}
        for lang_id, display_name, hidden, exts, filenames, shebangs in LANGUAGES:
            member_name = f"package/grammars/{lang_id}.json"
            assert member_name in members, f"Missing grammar JSON: {member_name}"
            obj = json.loads(tf.extractfile(members[member_name]).read())
            sanitize_grammar(lang_id, obj)
            scope_name = obj.get("scopeName")
            assert scope_name, f"Missing scopeName in {member_name}"
            assert scope_name not in seen_scopes, f"Duplicate scopeName '{scope_name}' in {lang_id}"
            seen_scopes.add(scope_name)
            (grammars_out / f"{lang_id}.json").write_text(minify_json(obj), encoding="utf-8")
            index_lines.append(
                "\t".join(
                    (
                        lang_id,
                        display_name,
                        scope_name,
                        "1" if hidden else "0",
                        ",".join(e.lower() for e in exts),
                        ",".join(f.lower() for f in filenames),
                        ",".join(s.lower() for s in shebangs),
                    )
                )
            )

    with open_tarball(args.themes_tgz, THEMES_URL) as tf:
        members = {m.name: m for m in tf.getmembers()}
        for theme_name in THEMES:
            member_name = f"package/themes/{theme_name}.json"
            assert member_name in members, f"Missing theme JSON: {member_name}"
            obj = json.loads(tf.extractfile(members[member_name]).read())
            (themes_out / f"{theme_name}.json").write_text(minify_json(obj), encoding="utf-8")

    (output / "index.tsv").write_text("\n".join(index_lines) + "\n", encoding="utf-8")
    print(f"Imported {len(LANGUAGES)} grammars and {len(THEMES)} themes into {output}")


if __name__ == "__main__":
    main()
