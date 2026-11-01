-- 순번은 20자리 문자열입니다. Lua 숫자로 바꾸면 큰 정수의 정밀도가 사라집니다.
-- data는 만료되지만 watermark는 남겨 늦게 끝난 옛 조회의 재등록을 막습니다.
local previous = redis.call('GET', KEYS[2])
if previous and previous > ARGV[1] then
  return 0
end
redis.call('SET', KEYS[1], ARGV[2], 'PX', ARGV[3])
redis.call('SET', KEYS[2], ARGV[1])
return 1
