() => {
  const WIDTH = 1280;
  const HEIGHT = 720;
  const allowed = new Set(['text', 'rect', 'line', 'image', 'table', 'chart']);
  const slides = [...document.querySelectorAll('section.slide')];
  const target = Number(document.body.dataset.pageTarget || slides.length);
  if (!Number.isInteger(target) || target < 3 || target > 40) {
    throw new Error(`data-page-target 必须为 3–40 的整数（用户指定几页就写几页），当前为 ${document.body.dataset.pageTarget}`);
  }
  if (slides.length !== target) {
    throw new Error(`页数不符：HTML 有 ${slides.length} 页，data-page-target=${target}`);
  }
  const round = value => Math.round(value * 100) / 100;
  // 一次渲染收集全部可修正问题后统一报错，避免"修一处又冒一处"把模型困在循环里。
  const problems = [];
  const transparent = value => !value || /^rgba\(\s*0\s*,\s*0\s*,\s*0\s*,\s*0\s*\)$/.test(value);
  const parseColor = value => transparent(value) ? null : value;
  const align = value => value === 'start' ? 'left' : value === 'end' ? 'right' : value;

  // rgba/8 位 hex 的 alpha 单独导出，构建脚本据此写入 PowerPoint 透明度。
  const parseAlpha = value => {
    const raw = (value || '').trim();
    if (!raw) return 1;
    const rgba = /^rgba?\(\s*[\d.]+\s*,\s*[\d.]+\s*,\s*[\d.]+\s*(?:,\s*([\d.]+)\s*)?\)$/i.exec(raw);
    if (rgba) return rgba[1] === undefined ? 1 : Math.max(0, Math.min(1, parseFloat(rgba[1])));
    const hex = /^#([0-9a-f]{8})$/i.exec(raw);
    if (hex) return Math.max(0, Math.min(1, parseInt(hex[1].slice(6), 16) / 255));
    return 1;
  };

  // 只按顶层逗号切分：rgba(0,0,0,.2) 内部的逗号不能当作分隔符。
  const splitTopLevel = value => {
    const parts = [];
    let depth = 0;
    let current = '';
    for (const char of value) {
      if (char === '(') depth += 1;
      else if (char === ')') depth -= 1;
      if (char === ',' && depth === 0) {
        parts.push(current);
        current = '';
      } else {
        current += char;
      }
    }
    if (current.trim()) parts.push(current);
    return parts;
  };

  const DIRECTIONS = {
    'to top': 0, 'to right': 90, 'to bottom': 180, 'to left': 270,
    'to top right': 45, 'to right top': 45, 'to bottom right': 135, 'to right bottom': 135,
    'to bottom left': 225, 'to left bottom': 225, 'to top left': 315, 'to left top': 315,
  };

  // linear-gradient 转成 {angle(deg), stops[{color, alpha, position}]}；构建脚本按 CSS 角度换算 PowerPoint 角度。
  const parseGradient = (value, where) => {
    if (!value || value === 'none') return null;
    const raw = value.trim();
    if (!/^linear-gradient\(/i.test(raw)) {
      throw new Error(`${where} 只支持 linear-gradient 渐变，当前为：${raw.slice(0, 60)}`);
    }
    const body = raw.replace(/^linear-gradient\(/i, '').replace(/\)$/, '');
    const parts = splitTopLevel(body).map(part => part.trim()).filter(Boolean);
    let angle = 180;
    let start = 0;
    if (/^-?[\d.]+deg$/i.test(parts[0])) {
      angle = parseFloat(parts[0]);
      start = 1;
    } else if (/^to\s+/i.test(parts[0])) {
      const key = parts[0].toLowerCase().replace(/\s+/g, ' ');
      if (!(key in DIRECTIONS)) throw new Error(`${where} 渐变方向不支持：${parts[0]}`);
      angle = DIRECTIONS[key];
      start = 1;
    }
    const rawStops = parts.slice(start);
    if (rawStops.length < 2) throw new Error(`${where} 渐变至少需要 2 个色标`);
    const stops = rawStops.map((stop, index) => {
      const match = /^(#[0-9a-fA-F]{3,8}|rgba?\([^)]*\)|[a-zA-Z]+)\s*(?:(-?[\d.]+)%)?$/.exec(stop);
      if (!match) throw new Error(`${where} 渐变色标无法解析：${stop}`);
      if (/^transparent$/i.test(match[1])) {
        throw new Error(`${where} 渐变色标不支持 transparent，请改用具体颜色`);
      }
      const position = match[2] === undefined
        ? (index / (rawStops.length - 1)) * 100
        : parseFloat(match[2]);
      return {
        color: match[1],
        alpha: parseAlpha(match[1]),
        position: Math.max(0, Math.min(100, position)),
      };
    });
    return { angle: ((angle % 360) + 360) % 360, stops };
  };

  // box-shadow 只取第一段外阴影，转成 {dx,dy,blur,alpha}；内阴影与多层阴影不支持。
  const parseShadow = (value, where) => {
    if (!value || value === 'none') return null;
    const raw = value.trim();
    if (/inset/i.test(raw)) {
      throw new Error(`${where} 不支持 inset 内阴影，请改用普通外阴影`);
    }
    const first = splitTopLevel(raw)[0].trim();
    const colorMatch = /(rgba?\([^)]*\)|#[0-9a-fA-F]{3,8})/i.exec(first);
    const shade = colorMatch ? colorMatch[1] : 'rgba(15,23,42,0.18)';
    const rest = colorMatch
      ? `${first.slice(0, colorMatch.index)} ${first.slice(colorMatch.index + colorMatch[1].length)}`
      : first;
    const lengths = (rest.match(/-?[\d.]+px/g) || []).map(parseFloat);
    if (lengths.length < 2) return null;
    return {
      dx: lengths[0],
      dy: lengths[1],
      blur: lengths[2] === undefined ? 0 : Math.max(0, lengths[2]),
      color: shade,
      alpha: parseAlpha(shade),
    };
  };

  // flex/grid 的 align-items 决定文本框在自身高度内是顶对齐、居中还是底对齐。
  const verticalAlignOf = style => {
    const display = style.display || '';
    if (!display.includes('flex') && !display.includes('grid')) return 'top';
    const items = (style.alignItems || '').toLowerCase();
    if (items.includes('center') || items.includes('baseline')) return 'middle';
    if (items.includes('end')) return 'bottom';
    return 'top';
  };

  const result = slides.map((slide, slideIndex) => {
    const page = slideIndex + 1;
    const base = slide.getBoundingClientRect();
    if (Math.abs(base.width - WIDTH) > 0.5 || Math.abs(base.height - HEIGHT) > 0.5) {
      throw new Error(`第 ${page} 页尺寸错误：${round(base.width)}×${round(base.height)}，必须为 1280×720`);
    }
    for (const node of slide.querySelectorAll('*')) {
      if (node.matches('[data-ppt]') && node.parentElement.closest('[data-ppt]')) {
        throw new Error(`第 ${page} 页元素 ${node.dataset.pptId || node.dataset.ppt} 嵌套在另一个 data-ppt 内，无法导出；请改为并列元素`);
      }
      if (node.closest('[data-ppt]') || ['SCRIPT', 'STYLE'].includes(node.tagName)) continue;
      const nodeStyle = getComputedStyle(node);
      if (!transparent(nodeStyle.backgroundColor) || nodeStyle.backgroundImage !== 'none' || parseFloat(nodeStyle.borderTopWidth) > 0) {
        throw new Error(`第 ${page} 页存在未标注 data-ppt 的可见背景或边框：<${node.tagName.toLowerCase()}>`);
      }
      const directText = [...node.childNodes]
        .filter(child => child.nodeType === Node.TEXT_NODE)
        .map(child => child.textContent.trim()).join('');
      if (directText || ['IMG', 'SVG', 'CANVAS', 'VIDEO'].includes(node.tagName)) {
        throw new Error(`第 ${page} 页存在未标注 data-ppt 的可见内容：<${node.tagName.toLowerCase()}> ${directText.slice(0, 40)}`);
      }
      for (const pseudo of ['::before', '::after']) {
        const content = getComputedStyle(node, pseudo).content;
        if (content && content !== 'none' && content !== 'normal' && content !== '""') {
          throw new Error(`第 ${page} 页 <${node.tagName.toLowerCase()}> 使用伪元素内容，无法导出；请改为真实 data-ppt 元素`);
        }
      }
    }
    const elements = [...slide.querySelectorAll('[data-ppt]')]
      .filter(node => !node.parentElement.closest('[data-ppt]'))
      .map((node, elementIndex) => {
        const type = node.dataset.ppt;
        const id = node.dataset.pptId || `s${page}-e${elementIndex + 1}`;
        if (!allowed.has(type)) throw new Error(`第 ${page} 页元素 ${id} 类型不支持：${type}`);
        const rect = node.getBoundingClientRect();
        const style = getComputedStyle(node);
        if (rect.width <= 0 || rect.height <= 0) throw new Error(`第 ${page} 页元素 ${id} 宽或高为 0`);
        const x = round(rect.left - base.left);
        const y = round(rect.top - base.top);
        if (x < -0.5 || y < -0.5 || x + rect.width > WIDTH + 0.5 || y + rect.height > HEIGHT + 0.5) {
          throw new Error(`第 ${page} 页元素 ${id} 越界：x=${x}, y=${y}, width=${round(rect.width)}, height=${round(rect.height)}`);
        }
        if (style.transform !== 'none') throw new Error(`第 ${page} 页元素 ${id} 不支持 CSS transform`);
        const item = {
          id, type, x, y, width: round(rect.width), height: round(rect.height),
          fillColor: parseColor(style.backgroundColor),
          fillAlpha: parseAlpha(style.backgroundColor),
          borderColor: style.borderTopWidth !== '0px' ? style.borderTopColor : null,
          borderWidth: parseFloat(style.borderTopWidth) || 0,
          radius: parseFloat(style.borderTopLeftRadius) || 0,
        };
        if (type === 'text') {
          // 分别判断宽/高溢出，避免"宽度不够却让模型加高"的无解循环。
          const needWidth = node.scrollWidth;
          const needHeight = node.scrollHeight;
          const widthTight = needWidth > node.clientWidth + 1;
          const heightTight = needHeight > node.clientHeight + 1;
          if (widthTight || heightTight) {
            const advice = [];
            if (widthTight) advice.push(`宽 ${node.clientWidth}px → ≥${needWidth + 4}px 或减小字号/缩短文案`);
            if (heightTight) advice.push(`高 ${node.clientHeight}px → ≥${needHeight + 8}px 或减少行数/减小字号`);
            problems.push(`第 ${page} 页元素 ${id} 文字溢出：内容需要 ${needWidth}px 宽 × ${needHeight}px 高，当前框 ${node.clientWidth}px × ${node.clientHeight}px；请调整 ${advice.join('；')}`);
          }
          if (node.querySelector('*:not(br)')) throw new Error(`第 ${page} 页元素 ${id} 不支持行内混排或嵌套标签；请拆成多个 text 元素，仅保留 <br> 换行`);
          if (style.backgroundImage !== 'none') throw new Error(`第 ${page} 页元素 ${id} 文本不支持背景图片`);
          item.text = node.innerText.replace(/\r/g, '').trim();
          item.fontSize = parseFloat(style.fontSize);
          item.fontWeight = parseInt(style.fontWeight, 10) || 400;
          item.fontFamily = style.fontFamily.split(',')[0].trim().replace(/^['"]|['"]$/g, '');
          item.lineHeight = style.lineHeight === 'normal' ? parseFloat(style.fontSize) * 1.35 : parseFloat(style.lineHeight);
          item.color = style.color;
          item.textAlign = align(style.textAlign);
          item.verticalAlign = verticalAlignOf(style);
        } else if (type === 'image') {
          if (node.tagName !== 'IMG') {
            throw new Error(`第 ${page} 页元素 ${id} 图片必须使用 <img>，当前为 <${node.tagName.toLowerCase()}>；div/background 无法导出为图片`);
          }
          item.src = node.getAttribute('src') || '';
          if (/^(https?:)?\/\//i.test(item.src)) throw new Error(`第 ${page} 页元素 ${id} 不允许远程图片：${item.src}`);
          if (!item.src) throw new Error(`第 ${page} 页元素 ${id} 缺少图片 src`);
          if (/^data:/i.test(item.src) && !/^data:image\/(png|jpe?g);base64,/i.test(item.src)) {
            throw new Error(`第 ${page} 页元素 ${id} data URI 不支持：仅允许 PNG/JPEG 栅格图片，禁止 SVG`);
          }
          if (!node.complete || !node.naturalWidth || !node.naturalHeight) {
            throw new Error(`第 ${page} 页元素 ${id} 图片未加载或自然尺寸为 0：${item.src.slice(0, 120)}`);
          }
          item.naturalWidth = node.naturalWidth;
          item.naturalHeight = node.naturalHeight;
        } else if (type === 'table') {
          const tableRows = [...node.querySelectorAll('tr')];
          item.rows = tableRows.map(row => {
            const rowStyle = getComputedStyle(row);
            return [...row.children].filter(cell => ['TD', 'TH'].includes(cell.tagName)).map(cell => {
              const cellStyle = getComputedStyle(cell);
              return {
                text: cell.innerText.replace(/\r/g, '').trim(),
                header: cell.tagName === 'TH',
                backgroundColor: parseColor(transparent(cellStyle.backgroundColor) ? rowStyle.backgroundColor : cellStyle.backgroundColor),
                color: cellStyle.color,
                fontSize: parseFloat(cellStyle.fontSize),
                fontWeight: parseInt(cellStyle.fontWeight, 10) || 400,
                textAlign: align(cellStyle.textAlign),
              };
            });
          });
          if (!item.rows.length || !item.rows[0].length) throw new Error(`第 ${page} 页元素 ${id} 表格为空`);
          item.columnWidths = [...item.rows[0]].map((_, index) => round(tableRows[0].children[index].getBoundingClientRect().width));
          item.rowHeights = tableRows.map(row => round(row.getBoundingClientRect().height));
        } else if (type === 'chart') {
          try { item.chart = JSON.parse(node.dataset.chart || ''); }
          catch { throw new Error(`第 ${page} 页元素 ${id} 的 data-chart 不是合法 JSON`); }
        } else if (type === 'rect') {
          const gradient = parseGradient(style.backgroundImage, `第 ${page} 页元素 ${id}`);
          if (gradient) {
            item.fillGradient = gradient;
            item.fillColor = null;
            item.fillAlpha = 1;
          }
          const shadow = parseShadow(style.boxShadow, `第 ${page} 页元素 ${id}`);
          if (shadow) item.shadow = shadow;
        }
        return item;
      });
    if (!elements.length) throw new Error(`第 ${page} 页没有 data-ppt 元素`);
    const slideStyle = styleOf(slide);
    const slideGradient = parseGradient(slideStyle.backgroundImage, `第 ${page} 页背景`);
    return {
      index: page,
      backgroundColor: slideGradient ? null : parseColor(slideStyle.backgroundColor),
      backgroundAlpha: slideGradient ? 1 : parseAlpha(slideStyle.backgroundColor),
      backgroundGradient: slideGradient,
      notes: slide.dataset.notes || '',
      elements,
    };
  });
  function styleOf(node) { return getComputedStyle(node); }
  if (problems.length) {
    throw new Error(`共 ${problems.length} 处需要修正：\n${problems.slice(0, 12).join('\n')}${problems.length > 12 ? `\n…另有 ${problems.length - 12} 处` : ''}`);
  }
  return { version: 1, width: WIDTH, height: HEIGHT, pageTarget: target, slides: result };
}
