-- Shift TV's album player for mpv (MusicPlayerActivity on Fire TV): the cover, what's playing, and
-- Previous, Pause, Next and Stop. Shift TV writes this file and starts mpv with it.

local mp = require "mp"

local H = 1080             -- 1dp = 2px
local overlay = mp.create_osd_overlay("ass-events")
local ACCENT, QUIET, WHITE = "FF8C4F", "CCC2B8", "FFFFFF"
local BUTTON, BUTTON_TEXT, FOCUS, FOCUS_TEXT = "4F4549", "E5E1E6", "E5E1E6", "333031"
local COVER, GAP, TEXT = 480, 96, 1000
local buttons = { "previous", "pause", "next", "stop" }
local selected = 2

local function esc(s)
    return (tostring(s or ""):gsub("\\", "/"):gsub("{", "("):gsub("}", ")"):gsub("\n", " "))
end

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

-- One line of text, cut off (not wrapped) at the right edge of the text column.
local function text(x, y, size, color, s, right)
    return string.format("{\\an7\\pos(%d,%d)\\q2\\clip(%d,0,%d,%d)\\fs%d\\bord0\\shad0\\1c&H%s&\\fnRoboto}%s",
        x, y, x, right, H, size, color, esc(s))
end

-- A title in the largest size that fits, or cut short with dots.
local function fit(s)
    local n = 0
    for _ in s:gmatch("[^\128-\191]") do n = n + 1 end
    if n <= 24 then return s, 72 end
    if n <= 40 then return s, 46 end
    local cut, i = 0, 1
    for p in s:gmatch("()[^\128-\191]") do
        cut = cut + 1
        if cut == 40 then i = p break end
    end
    return s:sub(1, i - 1):gsub("%s+$", "") .. "...", 46
end

local function clock(sec)
    sec = math.floor(math.max(0, sec or 0))
    return string.format("%d:%02d", math.floor(sec / 60), sec % 60)
end

-- Shift TV puts "title<unit separator>artist" in the playlist.
local function song()
    local pos = mp.get_property_number("playlist-pos", 0)
    local entry = mp.get_property("playlist/" .. pos .. "/title") or ""
    local title, artist = entry:match("^(.-)\31(.*)$")
    return title or entry, artist or "", pos + 1, mp.get_property_number("playlist-count", 1)
end

local function render()
    local w, h = mp.get_osd_size()
    if not w or w == 0 or h == 0 then return end
    local W = H * w / h
    overlay.res_x, overlay.res_y = W, H
    local x0 = math.max(64, (W - COVER - GAP - TEXT) / 2)
    local y0 = (H - COVER) / 2
    -- The cover is mpv's picture, made smaller and moved to the left.
    mp.set_property_number("video-zoom", math.log(COVER / H) / math.log(2))
    mp.set_property_number("video-align-x", 2 * x0 / (W - COVER) - 1)

    local parts = {}
    if not mp.get_property_native("current-tracks/video") then
        table.insert(parts, rrect(x0, y0, COVER, COVER, 40, "2A221B"))
    end
    local x = x0 + COVER + GAP
    local right = math.min(x + TEXT, W - 48)
    local title, artist, n, count = song()
    table.insert(parts, text(x, y0 + 8, 28, ACCENT, (mp.get_property("options/title") or ""):upper(), right))
    local shown, size = fit(title)
    table.insert(parts, text(x, y0 + 56 + (72 - size) / 2, size, WHITE, shown, right))
    table.insert(parts, text(x, y0 + 146, 34, "E8DED5", artist, right))
    table.insert(parts, text(x, y0 + 202, 28, QUIET, string.format("Song %d of %d", n, count), right))

    local pos, dur = mp.get_property_number("time-pos", 0), mp.get_property_number("duration", 0)
    local bw = right - x
    table.insert(parts, rrect(x, y0 + 270, bw, 8, 4, WHITE, "CC"))
    if dur > 0 then table.insert(parts, rrect(x, y0 + 270, math.max(8, bw * math.min(1, pos / dur)), 8, 4, ACCENT)) end
    table.insert(parts, text(x, y0 + 292, 26, QUIET, clock(pos) .. (dur > 0 and " / " .. clock(dur) or ""), right))

    local labels = { "Previous", mp.get_property_native("pause") and "Play" or "Pause", "Next", "Stop" }
    local bx, by, bwid, bh = x, y0 + 372, 220, 80
    for i, label in ipairs(labels) do
        local on = i == selected
        if on then table.insert(parts, rrect(bx - 6, by - 6, bwid + 12, bh + 12, 46, ACCENT)) end
        table.insert(parts, rrect(bx, by, bwid, bh, 40, on and FOCUS or BUTTON, on and "00" or "33"))
        table.insert(parts, string.format("{\\an5\\pos(%d,%d)\\fs28\\bord0\\shad0\\b1\\1c&H%s&\\fnRoboto}%s",
            bx + bwid / 2, by + bh / 2, on and FOCUS_TEXT or BUTTON_TEXT, label))
        bx = bx + bwid + 24
    end
    local note = mp.get_property("current-ao") == "null" and "No sound: this PC has no speakers or HDMI sound connected." or "Back stops the album."
    table.insert(parts, text(x, by + bh + 28, 24, QUIET, note, right))
    overlay.data = table.concat(parts, "\n")
    overlay:update()
end

local function previous()
    -- Like any music player: back to the start of the song, or to the one before if it just started.
    if mp.get_property_number("time-pos", 0) > 3 or mp.get_property_number("playlist-pos", 0) == 0 then
        mp.commandv("seek", "0", "absolute")
    else
        mp.command("playlist-prev")
    end
end
-- "weak": on the last song, Next does nothing rather than ending the album.
local function next_song() mp.command("playlist-next weak") end
local function playpause() mp.set_property_native("pause", not mp.get_property_native("pause")) end

local function key(name, fn)
    mp.add_forced_key_binding(nil, "shifttv-" .. name, function() fn(); render() end)
end
key("left", function() selected = math.max(1, selected - 1) end)
key("right", function() selected = math.min(#buttons, selected + 1) end)
key("next", next_song)
key("previous", previous)
key("playpause", playpause)
key("ok", function()
    local b = buttons[selected]
    if b == "previous" then previous()
    elseif b == "pause" then playpause()
    elseif b == "next" then next_song()
    else mp.command("quit") end
end)

-- Shift TV's background behind the cover. mpv 0.38 renamed the setting; the one it doesn't know does nothing.
mp.set_property("background-color", "#101418")
mp.set_property("background", "#101418")

for _, p in ipairs({ "pause", "playlist-pos", "duration", "osd-dimensions", "current-ao", "current-tracks/video" }) do
    mp.observe_property(p, "native", render)
end
mp.add_periodic_timer(1, render)
