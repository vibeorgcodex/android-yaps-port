"""Native Android activity tree coordinates shared by screenshot and load checks."""
import re

PACKAGE = "org.vibeorg.yaps"
TAB_NAMES = ("tab_home", "tab_music", "tab_cinema", "tab_books", "tab_collection")

VIEW = re.compile(
    r"^(?P<indent> +)(?P<class>[^ \t{]+)\{\S+ (?P<public>\S+) (?P<private>\S+) "
    r"(?P<left>-?\d+),(?P<top>-?\d+)-(?P<right>-?\d+),(?P<bottom>-?\d+)(?P<tail>[^}]*)\}$"
)
RESOURCE = re.compile(r"\b(?:app|" + re.escape(PACKAGE) + r"):id/([a-z0-9_]+)\b")


def parse_views(hierarchy, package=PACKAGE):
    """Turn local Android View frames into window coordinates. Scroll offsets are not applied."""
    resources = RESOURCE
    if package != PACKAGE:
        resources = re.compile(r"\b(?:app|" + re.escape(PACKAGE) + "|" + re.escape(package) + r"):id/([a-z0-9_]+)\b")
    visible = {}
    ancestors = []
    ours = False
    for line in hierarchy.splitlines():
        if line.lstrip().startswith("ACTIVITY "):
            ours = line.lstrip().startswith(f"ACTIVITY {package}/")
            ancestors.clear()
        if not ours:
            continue
        match = VIEW.match(line)
        if not match:
            continue
        indent = len(match["indent"])
        while ancestors and ancestors[-1][0] >= indent:
            ancestors.pop()
        _, parent_x, parent_y, parent_visible, tab = (
            ancestors[-1] if ancestors else (0, 0, 0, True, None)
        )
        x, y, right, bottom = (int(match[key]) for key in ("left", "top", "right", "bottom"))
        drawn = parent_visible and match["public"].startswith("V")
        resource = resources.search(match["tail"])
        name = resource[1] if resource else None
        if name in TAB_NAMES:
            tab = name
        if tab and match["class"].endswith("BottomChromeView$TabTile"):
            name = f"{tab}_tile"
        ancestors.append((indent, parent_x + x, parent_y + y, drawn, tab))
        if name and drawn and right > x and bottom > y:
            visible[name] = {
                "bounds": (parent_x + x, parent_y + y, parent_x + right, parent_y + bottom),
                "selected": "S" in match["private"],
            }
    return visible
