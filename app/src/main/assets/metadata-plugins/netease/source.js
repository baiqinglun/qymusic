/* QYMusic 内置元数据插件：网易云音乐（与 Lyrico 插件格式一致） */

var HEADERS = {
  'User-Agent': 'Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0 Mobile Safari/537.36',
  'Referer': 'https://music.163.com/'
};

function __esc(value) { return encodeURIComponent(String(value == null ? '' : value)); }

function __httpJson(url) {
  return JSON.parse(Platform.http.getText(url, { headers: HEADERS }));
}

function __joinArtists(list) {
  if (!list || !list.length) return '';
  var names = [];
  for (var i = 0; i < list.length; i++) {
    var item = list[i];
    names.push(typeof item === 'string' ? item : (item && item.name) || '');
  }
  return names.filter(function (name) { return !!name; }).join(' / ');
}

function __searchSongs(keyword, page, pageSize) {
  var offset = (Math.max(1, page) - 1) * pageSize;
  var data = __httpJson(
    'https://music.163.com/api/search/get/web?s=' + __esc(keyword) +
    '&type=1&offset=' + offset + '&limit=' + pageSize
  );
  var songs = (data && data.result && data.result.songs) || [];
  var out = [];
  for (var i = 0; i < songs.length; i++) {
    var song = songs[i];
    out.push({
      id: String(song.id),
      title: song.name || '',
      artist: __joinArtists(song.artists),
      album: (song.album && song.album.name) || '',
      duration: song.duration || 0,
      picUrl: ''
    });
  }
  return out;
}

function __bestMatch(candidates, title, artist, durationMs) {
  var best = null;
  var bestScore = -1;
  var lowerTitle = String(title || '').toLowerCase();
  var lowerArtist = String(artist || '').toLowerCase();
  for (var i = 0; i < candidates.length; i++) {
    var item = candidates[i];
    var itemTitle = String(item.name || item.title || '').toLowerCase();
    var itemArtist = __joinArtists(item.artists || item.singers).toLowerCase();
    var score = 0;
    if (itemTitle && lowerTitle.indexOf(itemTitle) >= 0) score += 2;
    if (itemTitle && itemTitle.indexOf(lowerTitle) >= 0) score += 2;
    if (itemArtist && lowerArtist.indexOf(itemArtist) >= 0) score += 2;
    if (i === 0) score += 1;
    var itemDuration = item.duration || 0;
    if (durationMs > 0 && itemDuration > 0) {
      var diff = Math.abs(itemDuration - durationMs);
      if (diff <= 3000) score += 3;
      else if (diff <= 8000) score += 1;
      else if (diff > 20000) score -= 2;
    }
    if (score > bestScore) {
      bestScore = score;
      best = item;
    }
  }
  return best;
}

function __centis(tag) {
  var m = String(tag).match(/\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?\]/);
  if (!m) return -1;
  var frac = m[3] ? parseInt(m[3], 10) : 0;
  if (String(m[3] || '').length >= 3) frac = Math.round(frac / 10);
  return parseInt(m[1], 10) * 6000 + parseInt(m[2], 10) * 100 + frac;
}

function __mergeTranslation(original, translation) {
  var trans = {};
  String(translation || '').split(/\r?\n/).forEach(function (line) {
    var tags = line.match(/^\s*((?:\[[^\]]+\])+)/);
    if (!tags) return;
    var text = line.replace(/^\s*(?:\[[^\]]+\])+/, '').trim();
    if (!text) return;
    tags[1].match(/\[[^\]]+\]/g).forEach(function (tag) {
      var key = __centis(tag);
      if (key < 0) return;
      if (!trans[key]) trans[key] = [];
      trans[key].push(text);
    });
  });
  var out = [];
  String(original || '').split(/\r?\n/).forEach(function (line) {
    out.push(line);
    var tags = line.match(/^\s*((?:\[[^\]]+\])+)/);
    if (!tags) return;
    var body = line.replace(/^\s*(?:\[[^\]]+\])+/, '').trim();
    if (!body) return;
    tags[1].match(/\[[^\]]+\]/g).forEach(function (tag) {
      var key = __centis(tag);
      var list = key >= 0 ? trans[key] : null;
      if (list) list.forEach(function (text) { out.push(tag + text); });
    });
  });
  return out.join('\n');
}

function __pickSong(request) {
  var song = request.song || {};
  var keyword = [song.title, song.artist].filter(function (part) { return !!part; }).join(' ');
  var candidates = __searchSongs(keyword || song.title || '', 1, 10);
  return __bestMatch(candidates, song.title, song.artist, song.duration || 0);
}

/* ---- 逐字歌词（yrc）→ 增强型 LRC ---- */

function __msToLrcTime(ms) {
  ms = Math.max(0, Math.round(ms));
  var m = Math.floor(ms / 60000);
  var s = Math.floor((ms % 60000) / 1000);
  var cs = Math.floor((ms % 1000) / 10);
  var pad = function (n) { return n < 10 ? '0' + n : '' + n; };
  return pad(m) + ':' + pad(s) + '.' + pad(cs);
}

/* 逐行翻译按毫秒建索引，供 yrc 行精确对齐 */
function __tlyricMsMap(translation) {
  var map = {};
  String(translation || '').split(/\r?\n/).forEach(function (line) {
    var m = line.match(/^\s*\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?\](.*)$/);
    if (!m) return;
    var frac = m[3] || '';
    while (frac.length < 3) frac += '0';
    var text = m[4].trim();
    if (!text) return;
    var key = parseInt(m[1], 10) * 60000 + parseInt(m[2], 10) * 1000 + parseInt(frac, 10);
    if (!map[key]) map[key] = text;
  });
  return map;
}

function __yrcToLrc(yrc, translation) {
  var trans = __tlyricMsMap(translation);
  var out = [];
  String(yrc || '').split(/\r?\n/).forEach(function (line) {
    line = line.trim();
    if (!line) return;
    var head = line.match(/^\[(\d+),(\d+)\](.*)$/);
    if (head) {
      /* 词轴行：[start,dur](wordStart,wordDur,0)文本… → [mm:ss.xx]<mm:ss.xx>文本… */
      var start = parseInt(head[1], 10);
      var body = head[3] || '';
      var enhanced = '';
      var wordRe = /\((\d+),(\d+),\d+\)([^(]*)/g;
      var wm;
      while ((wm = wordRe.exec(body)) !== null) {
        enhanced += '<' + __msToLrcTime(parseInt(wm[1], 10)) + '>' + wm[3];
      }
      if (!enhanced) return;
      out.push('[' + __msToLrcTime(start) + ']' + enhanced);
      var t = trans[start];
      if (t) out.push('[' + __msToLrcTime(start) + ']' + t);
      return;
    }
    /* 元数据/制作信息行（JSON 格式）：转成普通文本行保留 */
    try {
      var meta = JSON.parse(line);
      if (meta && typeof meta.t === 'number' && meta.c) {
        var text = meta.c.map(function (part) { return part.tx || ''; }).join('').trim();
        if (text) out.push('[' + __msToLrcTime(meta.t) + ']' + text);
      }
    } catch (error) { /* 既不是词轴行也不是 JSON，跳过 */ }
  });
  return out.length ? out.join('\n') + '\n' : '';
}

/* v1 接口的普通 lrc 里制作信息是 JSON 行，转成普通带时间轴的文本行 */
function __normalizeV1Lrc(lrc) {
  return String(lrc || '').split(/\r?\n/).map(function (line) {
    var trimmed = line.trim();
    if (!trimmed) return line;
    try {
      var meta = JSON.parse(trimmed);
      if (meta && typeof meta.t === 'number' && meta.c) {
        var text = meta.c.map(function (part) { return part.tx || ''; }).join('').trim();
        if (text) return '[' + __msToLrcTime(meta.t) + ']' + text;
      }
    } catch (error) { /* 普通行原样保留 */ }
    return line;
  }).join('\n');
}

function searchSongs(request) {
  var pageSize = request.pageSize || 20;
  return __searchSongs(request.keyword || '', request.page || 1, pageSize);
}

function getLyrics(request) {
  var song = request.song || {};
  var match = __pickSong(request);
  if (!match) return [];
  var tags = {
    ti: match.title || song.title || '',
    ar: match.artist || song.artist || '',
    al: match.album || song.album || ''
  };

  /* v1 接口：有 yrc 字段的歌返回逐字歌词，没有时 lrc 为普通歌词 */
  try {
    var v1 = __httpJson(
      'https://music.163.com/api/song/lyric/v1?id=' + __esc(match.id) +
      '&_nmclfl=1&lv=-1&kv=-1&tv=-1&rv=-1&yv=-1'
    );
    if (v1 && typeof v1.code === 'number' && v1.code !== 200) v1 = null;
    if (v1) {
      var yrc = (v1.yrc && v1.yrc.lyric) || '';
      if (yrc) {
        var enhanced = __yrcToLrc(yrc, (v1.tlyric && v1.tlyric.lyric) || '');
        if (enhanced) {
          return [{ type: 'rawEnhancedLrc', tags: tags, rawEnhancedLrc: enhanced }];
        }
      }
      var lrcV1 = (v1.lrc && v1.lrc.lyric) || '';
      if (lrcV1) {
        return [{
          type: 'rawPlainLrc',
          tags: tags,
          rawPlainLrc: __mergeTranslation(__normalizeV1Lrc(lrcV1), (v1.tlyric && v1.tlyric.lyric) || '')
        }];
      }
    }
  } catch (error) {
    /* v1 不可用时退回老接口 */
  }

  var lyric = __httpJson(
    'https://music.163.com/api/song/lyric?id=' + __esc(match.id) + '&lv=1&kv=1&tv=-1'
  );
  var original = (lyric && lyric.lrc && lyric.lrc.lyric) || '';
  if (!original) return [];
  var merged = __mergeTranslation(original, (lyric.tlyric && lyric.tlyric.lyric) || '');
  return [{ type: 'rawPlainLrc', tags: tags, rawPlainLrc: merged }];
}

function searchCovers(request) {
  var match = __pickSong(request);
  if (!match) return [];
  var detail = __httpJson(
    'https://music.163.com/api/song/detail?id=' + __esc(match.id) +
    '&ids=%5B' + __esc(match.id) + '%5D'
  );
  var songs = (detail && detail.songs) || [];
  var picUrl = songs[0] && songs[0].album && songs[0].album.picUrl;
  if (!picUrl) return [];
  return [{ url: picUrl + '?param=1200y1200', width: 1200, height: 1200 }];
}
