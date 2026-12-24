-- lib/utils: store as LIB_UTILS on a lua_library object, then require('lib/utils').
-- Keep it ASCII and under 8000 characters, as any script.
local U = {}

local Fail = {} -- marks the player's mistakes, as opposed to the script's own

-- Ends the command with a message for the player unless ok is true; else returns ok.
-- The message is only formatted when the check fails: pass anything a player typed as
-- one of the values, not inside the message.
function U.check(ok, message, ...)
  if not ok then
    if select('#', ...) > 0 then message = message:format(...) end
    error(setmetatable({ text = message }, Fail), 0)
  end
  return ok
end

local function show(global, title, text)
  local format = mush.fn[global] -- the game's heading() and headerr(), if it has them
  if format then return format(title, text) end
  return title .. ': ' .. text
end

-- Runs body(...) as a command: what it returns is shown under heading(title, ...), or
-- nothing if it returns nothing; a failed U.check is shown with headerr(title, ...).
-- Anything else that goes wrong is a bug, and reaches the script's owner as usual.
-- Whatever body changed before a failed check stays changed, so check first.
function U.command(title, body, ...)
  local ran, result = pcall(body, ...)
  if ran then
    return result and show('heading', title, result) or ''
  end
  if getmetatable(result) == Fail then
    return show('headerr', title, result.text)
  end
  error(result, 0)
end

return U
