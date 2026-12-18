-- Shift's player controls for mpv (VideoPlayerActivity and Tracks.kt on Fire TV).
-- Draws the controls and the "Subtitles and audio" picker in Shift's style, works with a TV remote,
-- and tells Shift about track choices so they're remembered. Shift writes this file and starts mpv
-- with it; it isn't installed anywhere.

local mp = require "mp"
local utils = require "mp.utils"

-- Shift's sizes are in dp at 540 lines; mpv draws at 1080, so 1dp = 2px.
local W, H = 1920, 1080
local overlay = mp.create_osd_overlay("ass-events")
overlay.res_x, overlay.res_y = W, H

local ACCENT = "FF8C4F"    -- #4F8CFF as ASS BGR
local QUIET = "CCC2B8"     -- #B8C2CC
local PANEL = "2A221B"     -- #1B222A
local BUTTON = "4F4549"    -- #49454F
local BUTTON_TEXT = "E5E1E6"
local FOCUS_TEXT = "333031" -- #313033

local shown_until = 0
local picker = nil          -- { level = "top" | "sub" | "audio", index = 1, items = {...} }
local hide_timer = nil

local LANGS = {
    eng = "English", en = "English", spa = "Spanish", es = "Spanish", fre = "French", fra = "French", fr = "French",
    ger = "German", deu = "German", de = "German", ita = "Italian", it = "Italian", por = "Portuguese", pt = "Portuguese",
    jpn = "Japanese", ja = "Japanese", kor = "Korean", ko = "Korean", chi = "Chinese", zho = "Chinese", zh = "Chinese",
    rus = "Russian", ru = "Russian", ara = "Arabic", ar = "Arabic", hin = "Hindi", hi = "Hindi", dut = "Dutch", nld = "Dutch",
    nl = "Dutch", swe = "Swedish", sv = "Swedish", nor = "Norwegian", no = "Norwegian", dan = "Danish", da = "Danish",
    fin = "Finnish", fi = "Finnish", pol = "Polish", pl = "Polish", tur = "Turkish", tr = "Turkish", gre = "Greek",
    ell = "Greek", el = "Greek", heb = "Hebrew", he = "Hebrew", tha = "Thai", th = "Thai", vie = "Vietnamese", vi = "Vietnamese",
}

local function esc(s)
    return (tostring(s or ""):gsub("\\", "/"):gsub("{", "("):gsub("}", ")"):gsub("\n", " "))
end

local function clock(sec)
    if not sec or sec < 0 then sec = 0 end
    sec = math.floor(sec)
    local h, m, s = math.floor(sec / 3600), math.floor(sec % 3600 / 60), sec % 60
    if h > 0 then return string.format("%d:%02d:%02d", h, m, s) end
    return string.format("%d:%02d", m, s)
end

-- A rounded rectangle as an ASS drawing.
local function rrect(x, y, w, h, r, color, alpha)
    r = math.min(r, h / 2, w / 2)
    local k = r * 0.45
    local p = string.format(
        "m %d %d l %d %d b %d %d %d %d %d %d l %d %d b %d %d %d %d %d %d l %d %d b %d %d %d %d %d %d l %d %d b %d %d %d %d %d %d",
        x + r, y, x + w - r, y, x + w - k, y, x + w, y + k, x + w, y + r,
        x + w, y + h - r, x + w, y + h - k, x + w - k, y + h, x + w - r, y + h,
        x + r, y + h, x + k, y + h, x, y + h - k, x, y + h - r,
        x, y + r, x, y + k, x + k, y, x + r, y)
    return string.format("{\\an7\\pos(0,0)\\bord0\\shad0\\1c&H%s&\\1a&H%s&\\p1}%s{\\p0}", color, alpha or "00", p)
end

local function text(x, y, an, size, color, s, bold)
    return string.format("{\\an%d\\pos(%d,%d)\\fs%d\\bord0\\shad0\\b%d\\1c&H%s&\\1a&H00&\\fnRoboto}%s",
        an, x, y, size, bold and 1 or 0, color, esc(s))
end

local function lang_name(code)
    if not code or code == "" or code == "und" then return nil end
    return LANGS[code:lower()] or code
end

local function track_label(t)
    local parts = {}
    local name = lang_name(t.lang)
    if name then table.insert(parts, name) end
    -- A subtitle file's "title" is just its file name; leave it out.
    if t.title and t.title ~= "" and t.title ~= name and not t.external then table.insert(parts, t.title) end
    if #parts == 0 then table.insert(parts, "Track " .. t.id) end
    if t.forced then table.insert(parts, "forced") end
    if t.external then table.insert(parts, "from a file") end
    return table.concat(parts, " · ")
end

local function tracks(kind)
    local out = {}
    for _, t in ipairs(mp.get_property_native("track-list") or {}) do
        if t.type == kind then table.insert(out, t) end
    end
    return out
end

local function current(kind, off_label)
    local id = mp.get_property(kind == "sub" and "sid" or "aid")
    if kind == "audio" and id == "no" and not mp.get_property("current-ao") then return "Off (no sound device found)" end
    for _, t in ipairs(tracks(kind)) do
        if tostring(t.id) == id then return track_label(t) end
    end
    return off_label
end

-- The picker: Subtitles and audio first, then the list for the one chosen (Tracks.showPicker).
local function open_picker(level)
    if level == "sub" then
        local items = { { label = "Off", id = "no" } }
        for _, t in ipairs(tracks("sub")) do table.insert(items, { label = track_label(t), id = t.id, lang = t.lang }) end
        picker = { level = "sub", index = 1, items = items, title = "Subtitles" }
        for i, it in ipairs(items) do
            if it.id ~= "no" and mp.get_property("sid") == tostring(it.id) then picker.index = i end
        end
    elseif level == "audio" then
        local items = {}
        for _, t in ipairs(tracks("audio")) do table.insert(items, { label = track_label(t), id = t.id, lang = t.lang }) end
        if #items <= 1 then
            picker = nil
            mp.osd_message("This video has only one audio track.", 3)
            return
        end
        picker = { level = "audio", index = 1, items = items, title = "Audio" }
        for i, it in ipairs(items) do
            if mp.get_property("aid") == tostring(it.id) then picker.index = i end
        end
    else
        picker = {
            level = "top", index = 1, title = "Subtitles and audio",
            items = {
                { label = "Subtitles: " .. current("sub", "Off"), go = "sub" },
                { label = "Audio: " .. current("audio", "Default"), go = "audio" },
            },
        }
    end
end

local function render()
    local now = mp.get_time()
    local parts = {}
    local paused = mp.get_property_native("pause")
    local visible = picker == nil and (now < shown_until or paused)
    if visible then
        local pos = mp.get_property_native("time-pos") or 0
        local dur = mp.get_property_native("duration") or 0
        -- A dark band along the bottom, fading up (the controller's scrim).
        for i = 0, 11 do
            local a = string.format("%02X", 0xE8 - i * 0x10)
            local y0 = H - 408 + i * 34
            table.insert(parts, string.format("{\\an7\\pos(0,0)\\bord0\\shad0\\1c&H181410&\\1a&H%s&\\p1}m 0 %d l %d %d l %d %d l 0 %d{\\p0}",
                a, y0, W, y0, W, y0 + 34, y0 + 34))
        end
        local title = mp.get_property("force-media-title") or mp.get_property("media-title") or ""
        table.insert(parts, text(96, H - 200, 1, 44, "FFFFFF", title, false))
        -- Progress bar: 8px track, played part in the accent color, a knob at the playhead.
        local bx, by, bw = 96, H - 150, W - 192
        table.insert(parts, rrect(bx, by, bw, 8, 4, "FFFFFF", "CC"))
        if dur > 0 then
            local f = math.max(0, math.min(1, pos / dur))
            table.insert(parts, rrect(bx, by, math.max(8, bw * f), 8, 4, ACCENT))
            table.insert(parts, rrect(bx + bw * f - 12, by - 8, 24, 24, 12, "FFFFFF"))
        end
        table.insert(parts, text(bx, by + 52, 1, 28, QUIET, clock(pos), false))
        table.insert(parts, text(bx + bw, by + 52, 3, 28, QUIET, dur > 0 and clock(dur) or "", false))
        table.insert(parts, text(W / 2, by + 52, 2, 24, QUIET,
            "OK  play or pause      ◀  back 10 s      ▶  ahead 30 s      Menu  subtitles and audio      Back  exit", false))
        if paused then
            -- A large pause mark in the middle while paused.
            table.insert(parts, rrect(W / 2 - 70, H / 2 - 70, 140, 140, 70, "000000", "60"))
            table.insert(parts, rrect(W / 2 - 24, H / 2 - 30, 16, 60, 4, "FFFFFF"))
            table.insert(parts, rrect(W / 2 + 8, H / 2 - 30, 16, 60, 4, "FFFFFF"))
        end
    end
    if picker then
        -- ShiftDialog: 420dp wide, 24dp padding, 10dp between buttons, 40dp buttons.
        local pw, pad, bh, gap = 840, 48, 80, 20
        local n = #picker.items
        local ph = pad + 56 + gap + n * (bh + gap) - gap + pad
        local px, py = (W - pw) / 2, (H - ph) / 2
        table.insert(parts, string.format("{\\an7\\pos(0,0)\\bord0\\shad0\\1c&H000000&\\1a&H66&\\p1}m 0 0 l %d 0 l %d %d l 0 %d{\\p0}", W, W, H, H))
        table.insert(parts, rrect(px, py, pw, ph, 32, PANEL))
        table.insert(parts, text(px + pad, py + pad, 7, 44, "FFFFFF", picker.title, false))
        for i, it in ipairs(picker.items) do
            local y = py + pad + 56 + gap + (i - 1) * (bh + gap)
            if i == picker.index then
                table.insert(parts, rrect(px + pad - 6, y - 6, pw - 2 * pad + 12, bh + 12, (bh + 12) / 2, ACCENT))
                table.insert(parts, rrect(px + pad, y, pw - 2 * pad, bh, bh / 2, "E5E1E6"))
                table.insert(parts, text(px + pad + 32, y + bh / 2, 4, 28, FOCUS_TEXT, it.label, true))
            else
                table.insert(parts, rrect(px + pad, y, pw - 2 * pad, bh, bh / 2, BUTTON, "33"))
                table.insert(parts, text(px + pad + 32, y + bh / 2, 4, 28, BUTTON_TEXT, it.label, true))
            end
        end
    end
    -- Subtitles move up while the controls are showing, so they don't overlap.
    local sub_pos = visible and 78 or 100
    if mp.get_property_number("sub-pos") ~= sub_pos then mp.set_property_number("sub-pos", sub_pos) end
    overlay.data = table.concat(parts, "\n")
    overlay:update()
end

local function show(seconds)
    shown_until = mp.get_time() + (seconds or 4)
    render()
    if hide_timer then hide_timer:kill() end
    hide_timer = mp.add_timeout((seconds or 4) + 0.05, render)
end

local function choose()
    local it = picker.items[picker.index]
    if picker.level == "top" then
        open_picker(it.go)
    elseif picker.level == "sub" then
        mp.set_property("sid", tostring(it.id))
        mp.commandv("script-message", "shifttv-track", "sub", it.id == "no" and "" or (it.lang or "und"))
        picker = nil
    else
        mp.set_property("aid", tostring(it.id))
        if it.lang then mp.commandv("script-message", "shifttv-track", "audio", it.lang) end
        picker = nil
    end
    render()
end

local function key(name, fn)
    mp.add_forced_key_binding(nil, "shifttv-" .. name, fn)
end

key("ok", function()
    if picker then return choose() end
    if mp.get_time() >= shown_until and not mp.get_property_native("pause") then return show() end
    mp.set_property_native("pause", not mp.get_property_native("pause"))
    show()
end)
key("playpause", function()
    mp.set_property_native("pause", not mp.get_property_native("pause"))
    show()
end)
key("up", function()
    if picker then picker.index = math.max(1, picker.index - 1); return render() end
    show()
end)
key("down", function()
    if picker then picker.index = math.min(#picker.items, picker.index + 1); return render() end
    show()
end)
key("left", function()
    if picker then return end
    mp.commandv("seek", "-10", "relative", "exact")
    show()
end)
key("right", function()
    if picker then return end
    mp.commandv("seek", "30", "relative", "exact")
    show()
end)
key("menu", function()
    if picker then picker = nil else open_picker("top") end
    render()
end)
key("back", function()
    if picker then
        if picker.level == "top" then picker = nil else open_picker("top") end
        return render()
    end
    mp.command("quit")
end)

mp.observe_property("pause", "bool", function() render() end)
mp.observe_property("time-pos", "number", function()
    if mp.get_time() < shown_until or mp.get_property_native("pause") then render() end
end)
mp.register_event("file-loaded", function() show(4) end)
