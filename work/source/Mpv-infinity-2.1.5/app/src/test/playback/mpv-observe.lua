-- SPDX-License-Identifier: AGPL-3.0-or-later
mp.register_event("start-file", function() print("MPR start") end)
local function report(reason)
  local position = mp.get_property_number("time-pos")
  if not position then return end
  local values = {reason, position, mp.get_property("current-ao", "-"), mp.get_property_number("audio-out-params/samplerate", 0),
      mp.get_property("audio-codec-name", "-"), mp.get_property("file-format", "-"),
      mp.get_property_number("audio-bitrate", 0), mp.get_property_number("duration", 0)}
  print("MPR " .. table.concat(values, " "))
end
mp.register_event("file-loaded", function () report("loaded") end)
mp.register_event("playback-restart", function () report("restart") end)
mp.observe_property("time-pos","number", function (name, value) if value then report("tick") end end)
mp.add_periodic_timer(0.10,function() report("periodic") end)
mp.register_event("end-file", function(event)
  if event.reason == "error" then
    local err = tostring(event.error or event.mpv_error or "player")
    -- Only a bounded native error description. Never forward the URL.
    if err:find("://", 1, true) then err = "player" end
    print("MPR error " .. err:sub(1, 80))
  end
end)
