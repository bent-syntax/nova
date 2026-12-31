# the real router, but what does something is a fake
import re
t = open("../router.ratel", encoding="utf-8").read()
for n in ("router_route", "router_lights", "router_ha", "router_repair", "router_game_index", "router_find_game", "router_gaming_mode"):
    t, k = re.subn(r"\bfn %s\(" % n, "fn real_%s(" % n, t); assert k == 1, n
t = re.sub(r"(?ms)^test \".*?^}\n", "", t)
t += """
fn router_ha(service: str, data: str) -> ! { note("ha " + service) }
fn router_gaming_mode(game: str) -> str { "" }
fn router_game_index() -> {str: App} { {} }
fn router_find_game(q: str, exact: bool) -> &App { nil }
fn router_repair(text: str, names: [str]) -> str { text }
fn router_lights(t: str) -> bool! { t == "licht aan" }
let mut fake_dark = false
fn router_route(text: str) -> Reply! {
    if fake_dark { return Say(router_goodnight(false)) }
    match strings.toLower(text) {
        "licht aan" => Say("Oké."),
        "orca x" => Later(fn() -> str { sleep(0.3); "Orca klaar." }),
        "orca y" => Later(fn() -> str { "\\0" }),
        _ => Unknown,
    }
}
"""
open("router.ratel", "w", encoding="utf-8", newline="\n").write('use "./log.ratel"\n' + t)
s = open("stub_session.ratel", encoding="utf-8").read(); real = re.search(r"(?m)^let SESSION_TRIGGER = .*$", open("../session.ratel", encoding="utf-8").read())[0]
open("session.ratel", "w", encoding="utf-8", newline="\n").write(s.replace('let SESSION_TRIGGER = regex.new("prompt")', real))
