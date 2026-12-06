() => {
  const WIDTH = 1280;
  const HEIGHT = 720;
  const allowed = new Set(['text', 'rect', 'line', 'image', 'table', 'chart']);
  const slides = [...document.querySelectorAll('section.slide')];
  const target = Number(document.body.dataset.pageTarget || slides.length);
  if (!Number.isInteger(target) || target < 6 || target > 40) {
    throw new Error(`data-page-target 必须为 6–40 的整数，当前为 ${document.body.dataset.pageTarget}`);
  }
  if (slides.length !== target) {
    throw new Error(`页数不符：HTML 有 ${slides.length} 页，data-page-target=${target}`);
  }
  const round = value => Math.round(value * 100) / 100;
  const transparent = value => !value || /^rgba\(\s*0\s*,\s*0\s*,\s*0\s*,\s*0\s*\)$/.test(value);
  const parseColor = value => transparent(value) ? null : value;
  const align = value => value === 'start' ? 'left' : value === 'end' ? 'right' : value;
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
          borderColor: style.borderTopWidth !== '0px' ? style.borderTopColor : null,
          borderWidth: parseFloat(style.borderTopWidth) || 0,
          radius: parseFloat(style.borderTopLeftRadius) || 0,
        };
        if (type === 'text') {
          if (node.scrollWidth > node.clientWidth + 1 || node.scrollHeight > node.clientHeight + 1) {
            throw new Error(`第 ${page} 页元素 ${id} 文字溢出：scroll=${node.scrollWidth}×${node.scrollHeight}, box=${node.clientWidth}×${node.clientHeight}`);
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
        } else if (type === 'rect' && style.backgroundImage !== 'none') {
          throw new Error(`第 ${page} 页元素 ${id} 不支持渐变或图片背景`);
        }
        return item;
      });
    if (!elements.length) throw new Error(`第 ${page} 页没有 data-ppt 元素`);
    return {
      index: page,
      backgroundColor: parseColor(styleOf(slide).backgroundColor),
      notes: slide.dataset.notes || '',
      elements,
    };
  });
  function styleOf(node) { return getComputedStyle(node); }
  return { version: 1, width: WIDTH, height: HEIGHT, pageTarget: target, slides: result };
}
