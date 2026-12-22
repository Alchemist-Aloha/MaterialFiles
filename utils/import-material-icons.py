#!/usr/bin/env python3
"""Import file icons from https://github.com/material-extensions/vscode-material-icon-theme

Usage: utils/import-material-icons.py <package directory>
where the package directory is extracted from the output of `npm pack material-icon-theme`.
"""
import json
import re
import shutil
import sys
from pathlib import Path

# Used by MimeTypeIcon.
FALLBACK_ICONS = {
    'android', 'audio', 'certificate', 'document', 'email', 'epub', 'file', 'folder', 'font',
    'image', 'pdf', 'powerpoint', 'table', 'video', 'word', 'xml', 'zip'
}
# More likely to be AVCHD video than TypeScript here.
IGNORED_EXTENSIONS = {'mts'}

package = Path(sys.argv[1])
output = Path(__file__).parent.parent / 'app/src/main/assets/material_icons'
theme = json.loads((package / 'dist/material-icons.json').read_text())


def normalize_directory(name):
    """The theme lists every directory name as x, .x, _x, -x and __x__."""
    match = re.fullmatch('__(.+)__', name)
    return match[1] if match else re.sub('^[._-]', '', name)


index = {'extension': {}, 'file': {}, 'directory': {}}
for name, icon in theme['fileExtensions'].items():
    if name not in IGNORED_EXTENSIONS:
        index['extension'][name.lower()] = icon
for name, icon in theme['fileNames'].items():
    # Names with a parent directory aren't supported.
    if '/' not in name:
        index['file'][name.lower()] = icon
for name, icon in theme['folderNames'].items():
    index['directory'][normalize_directory(name).lower()] = icon

shutil.rmtree(output, ignore_errors=True)
output.mkdir(parents=True)
definitions = theme['iconDefinitions']
icons = FALLBACK_ICONS.union(*(names.values() for names in index.values()))
for icon in sorted(icons):
    for variant in (icon, icon + '_light'):
        if variant in definitions:
            source = package / 'dist' / definitions[variant]['iconPath']
            shutil.copyfile(source, output / f'{variant}.svg')
with (output / 'index.txt').open('w') as file:
    for kind, names in index.items():
        for icon in sorted(set(names.values())):
            print(kind, icon, *sorted(n for n, i in names.items() if i == icon), sep='\t',
                  file=file)
