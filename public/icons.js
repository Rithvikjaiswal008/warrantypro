// Lucide-compatible SVG icons (20-24px, consistent 1.8 stroke), created safely via DOM NS.
const SVG_NS = "http://www.w3.org/2000/svg";

const ICON_PATHS = {
  house: [
    ["path", { d: "M3 10.5L12 3l9 7.5" }],
    ["path", { d: "M5 9.5V20a1 1 0 0 0 1 1h12a1 1 0 0 0 1-1V9.5" }],
    ["path", { d: "M9 21v-7h6v7" }],
  ],
  package: [
    ["path", { d: "M12 3l8 4.5v9L12 21l-8-4.5v-9L12 3z" }],
    ["path", { d: "M12 12l8-4.5M12 12v9M12 12L4 7.5" }],
  ],
  scanLine: [
    ["path", { d: "M3 7V5a2 2 0 0 1 2-2h2M17 3h2a2 2 0 0 1 2 2v2M21 17v2a2 2 0 0 1-2 2h-2M7 21H5a2 2 0 0 1-2-2v-2" }],
    ["path", { d: "M7 12h10" }],
  ],
  fileText: [
    ["path", { d: "M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z" }],
    ["path", { d: "M14 2v6h6M8 13h8M8 17h6" }],
  ],
  bell: [
    ["path", { d: "M18 8a6 6 0 1 0-12 0c0 7-3 9-3 9h18s-3-2-3-9" }],
    ["path", { d: "M13.73 21a2 2 0 0 1-3.46 0" }],
  ],
  wrench: [
    ["path", { d: "M14.7 6.3a1 1 0 0 0 0 1.4l1.6 1.6a1 1 0 0 0 1.4 0l3.77-3.77a6 6 0 0 1-7.94 7.94l-6.91 6.91a2.12 2.12 0 0 1-3-3l6.91-6.91a6 6 0 0 1 7.94-7.94l-3.76 3.76z" }],
  ],
  users: [
    ["path", { d: "M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2" }],
    ["circle", { cx: "9", cy: "7", r: "4" }],
    ["path", { d: "M22 21v-2a4 4 0 0 0-3-3.87M16 3.13a4 4 0 0 1 0 7.75" }],
  ],
  lifeBuoy: [
    ["circle", { cx: "12", cy: "12", r: "10" }],
    ["circle", { cx: "12", cy: "12", r: "4" }],
    ["path", { d: "M4.93 4.93l4.24 4.24M14.83 14.83l4.24 4.24M14.83 9.17l4.24-4.24M4.93 19.07l4.24-4.24" }],
  ],
  messageCircle: [
    ["path", { d: "M21 11.5a8.38 8.38 0 0 1-.9 3.8 8.5 8.5 0 0 1-7.6 4.7 8.38 8.38 0 0 1-3.8-.9L3 21l1.9-5.7a8.38 8.38 0 0 1-.9-3.8 8.5 8.5 0 0 1 4.7-7.6 8.38 8.38 0 0 1 3.8-.9h.5a8.48 8.48 0 0 1 8 8v.5z" }],
  ],
  ellipsis: [
    ["circle", { cx: "12", cy: "12", r: "1.5" }],
    ["circle", { cx: "19", cy: "12", r: "1.5" }],
    ["circle", { cx: "5", cy: "12", r: "1.5" }],
  ],
  plus: [["path", { d: "M12 5v14M5 12h14" }]],
  search: [["circle", { cx: "11", cy: "11", r: "7" }], ["path", { d: "M21 21l-4.35-4.35" }]],
  shield: [["path", { d: "M12 22s8-4 8-10V5l-8-3-8 3v7c0 6 8 10 8 10z" }]],
  user: [["path", { d: "M20 21v-2a4 4 0 0 0-4-4H8a4 4 0 0 0-4 4v2" }], ["circle", { cx: "12", cy: "7", r: "4" }]],
  settings: [
    ["circle", { cx: "12", cy: "12", r: "3" }],
    ["path", { d: "M19.4 15a1.65 1.65 0 0 0 .33 1.82l.06.06a2 2 0 1 1-2.83 2.83l-.06-.06a1.65 1.65 0 0 0-1.82-.33 1.65 1.65 0 0 0-1 1.51V21a2 2 0 1 1-4 0v-.09a1.65 1.65 0 0 0-1-1.51 1.65 1.65 0 0 0-1.82.33l-.06.06a2 2 0 1 1-2.83-2.83l.06-.06a1.65 1.65 0 0 0 .33-1.82 1.65 1.65 0 0 0-1.51-1H3a2 2 0 1 1 0-4h.09a1.65 1.65 0 0 0 1.51-1 1.65 1.65 0 0 0-.33-1.82l-.06-.06a2 2 0 1 1 2.83-2.83l.06.06a1.65 1.65 0 0 0 1.82.33H9a1.65 1.65 0 0 0 1-1.51V3a2 2 0 1 1 4 0v.09a1.65 1.65 0 0 0 1 1.51 1.65 1.65 0 0 0 1.82-.33l.06-.06a2 2 0 1 1 2.83 2.83l-.06.06a1.65 1.65 0 0 0-.33 1.82V9c.68.3 1.15.96 1.2 1.71H21a2 2 0 1 1 0 4h-.09c-.75.05-1.41.52-1.51 1.29z" }],
  ],
  logOut: [["path", { d: "M9 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h4" }], ["path", { d: "M16 17l5-5-5-5M21 12H9" }]],
  sun: [
    ["circle", { cx: "12", cy: "12", r: "4" }],
    ["path", { d: "M12 2v2M12 20v2M4.93 4.93l1.41 1.41M17.66 17.66l1.41 1.41M2 12h2M20 12h2M4.93 19.07l1.41-1.41M17.66 6.34l1.41-1.41" }],
  ],
  moon: [["path", { d: "M21 12.79A9 9 0 1 1 11.21 3 7 7 0 0 0 21 12.79z" }]],
  x: [["path", { d: "M18 6L6 18M6 6l12 12" }]],
  download: [["path", { d: "M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4" }], ["path", { d: "M7 10l5 5 5-5M12 15V3" }]],
  upload: [["path", { d: "M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4" }], ["path", { d: "M17 8l-5-5-5 5M12 3v12" }]],
  trash: [["path", { d: "M3 6h18M8 6V4h8v2M19 6l-1 14a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2L5 6" }]],
  arrowLeft: [["path", { d: "M19 12H5M12 19l-7-7 7-7" }]],
  barChart: [["path", { d: "M18 20V10M12 20V4M6 20v-6" }]],
  check: [["path", { d: "M20 6L9 17l-5-5" }]],
  menu: [["path", { d: "M4 6h16M4 12h16M4 18h16" }]],
};

export function icon(name, size = 20) {
  const svg = document.createElementNS(SVG_NS, "svg");
  svg.setAttribute("width", String(size));
  svg.setAttribute("height", String(size));
  svg.setAttribute("viewBox", "0 0 24 24");
  svg.setAttribute("fill", "none");
  svg.setAttribute("stroke", "currentColor");
  svg.setAttribute("stroke-width", "1.8");
  svg.setAttribute("stroke-linecap", "round");
  svg.setAttribute("stroke-linejoin", "round");
  svg.setAttribute("aria-hidden", "true");
  svg.setAttribute("focusable", "false");
  for (const [tag, attrs] of ICON_PATHS[name] || ICON_PATHS.package) {
    const node = document.createElementNS(SVG_NS, tag);
    for (const [k, v] of Object.entries(attrs)) node.setAttribute(k, v);
    svg.appendChild(node);
  }
  return svg;
}

export function logoMark(size = 32) {
  const svg = document.createElementNS(SVG_NS, "svg");
  svg.setAttribute("width", String(size));
  svg.setAttribute("height", String(size));
  svg.setAttribute("viewBox", "0 0 64 64");
  svg.setAttribute("fill", "none");
  svg.setAttribute("aria-hidden", "true");
  const bg = document.createElementNS(SVG_NS, "rect");
  bg.setAttribute("width", "64"); bg.setAttribute("height", "64"); bg.setAttribute("rx", "14"); bg.setAttribute("fill", "#102440");
  const shield = document.createElementNS(SVG_NS, "path");
  shield.setAttribute("d", "M32 10L50 17V31C50 42.5 42.2 50.8 32 54C21.8 50.8 14 42.5 14 31V17L32 10Z");
  shield.setAttribute("fill", "#1D4ED8");
  const receipt = document.createElementNS(SVG_NS, "path");
  receipt.setAttribute("d", "M24 21H35L41 27V42L37.5 39.8L34 42L32 40.5L30 42L26.5 39.8L24 41.5V21Z");
  receipt.setAttribute("fill", "#FFFFFF");
  const fold = document.createElementNS(SVG_NS, "path");
  fold.setAttribute("d", "M35 21V27H41"); fold.setAttribute("fill", "#BFDBFE");
  const lines = document.createElementNS(SVG_NS, "path");
  lines.setAttribute("d", "M27.5 31H36.5M27.5 35H33.5");
  lines.setAttribute("stroke", "#102440"); lines.setAttribute("stroke-width", "2.2"); lines.setAttribute("stroke-linecap", "round");
  svg.append(bg, shield, receipt, fold, lines);
  return svg;
}
