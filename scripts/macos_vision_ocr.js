#!/usr/bin/env osascript -l JavaScript
// Enhanced on-device OCR for WarrantyPro on macOS using Apple Vision + PDFKit.
// - Groups recognized text boxes into logical rows (top-to-bottom, left-to-right) so
//   two-column Indian invoices keep labels & values on the same line (e.g. "Total: Rs. 58,990").
// - Supplies Indian retail & warranty customWords for sharper accuracy.
// - Handles JPG, PNG, HEIC, and scanned/multi-page PDFs.

ObjC.import("Foundation");
ObjC.import("AppKit");
ObjC.import("Vision");
ObjC.import("PDFKit");

var CUSTOM_WORDS = [
  "WarrantyPro", "GSTIN", "HSN", "CGST", "SGST", "IGST", "MRP", "IMEI", "Serial",
  "Warranty", "Croma", "Reliance", "Digital", "Flipkart", "Amazon", "Bajaj", "Vijay",
  "Samsung", "Apple", "AppleCare", "Sony", "Bravia", "LG", "OLED", "Dell", "XPS",
  "Bosch", "Whirlpool", "Daikin", "Voltas", "OnePlus", "Xiaomi", "Lenovo", "HP", "IFB",
  "Invoice", "Comprehensive", "Exclusions", "Authorised", "Authorized"
];

function groupObservationsIntoLines(results) {
  var items = [];
  var count = results.count;
  for (var i = 0; i < count; i++) {
    var obs = results.objectAtIndex(i);
    var cands = obs.topCandidates(1);
    if (!cands || cands.count === 0) continue;
    var text = ObjC.unwrap(cands.objectAtIndex(0).string);
    if (!text || text.trim().length === 0) continue;
    var box = obs.boundingBox;
    // Vision origin is bottom-left normalized [0..1]; invert Y so top is 0
    var yTop = 1.0 - (box.origin.y + box.size.height);
    var yMid = 1.0 - (box.origin.y + box.size.height / 2.0);
    var h = Math.max(0.012, box.size.height);
    items.push({
      text: text.trim(),
      x: box.origin.x,
      yTop: yTop,
      yMid: yMid,
      h: h
    });
  }
  if (items.length === 0) return "";

  // Sort top-to-bottom first, then left-to-right
  items.sort(function (a, b) {
    if (Math.abs(a.yMid - b.yMid) < Math.min(a.h, b.h) * 0.55) {
      return a.x - b.x;
    }
    return a.yMid - b.yMid;
  });

  // Group items sharing a horizontal baseline into rows
  var rows = [];
  for (var j = 0; j < items.length; j++) {
    var cur = items[j];
    var placed = false;
    for (var r = rows.length - 1; r >= Math.max(0, rows.length - 3); r--) {
      var row = rows[r];
      var tol = Math.max(row.avgH, cur.h) * 0.6;
      if (Math.abs(cur.yMid - row.avgY) <= tol) {
        row.items.push(cur);
        row.avgY = (row.avgY * (row.items.length - 1) + cur.yMid) / row.items.length;
        row.avgH = Math.max(row.avgH, cur.h);
        placed = true;
        break;
      }
    }
    if (!placed) {
      rows.push({ avgY: cur.yMid, avgH: cur.h, items: [cur] });
    }
  }

  var lines = [];
  for (var k = 0; k < rows.length; k++) {
    rows[k].items.sort(function (a, b) { return a.x - b.x; });
    lines.push(rows[k].items.map(function (it) { return it.text; }).join("  "));
  }
  return lines.join("\n");
}

function runRequest(handler) {
  var request = $.VNRecognizeTextRequest.alloc.init;
  request.setRecognitionLevel($.VNRequestTextRecognitionLevelAccurate);
  request.setUsesLanguageCorrection(true);
  request.setRecognitionLanguages($(["en-IN", "en-US"]));
  request.setCustomWords($(CUSTOM_WORDS));
  var errRef = Ref();
  var ok = handler.performRequestsError($([request]), errRef);
  if (!ok) {
    var msg = errRef[0] ? ObjC.unwrap(errRef[0].localizedDescription) : "Vision request failed";
    throw new Error(msg);
  }
  var results = request.results;
  if (!results) return "";
  return groupObservationsIntoLines(results);
}

function ocrImageUrl(url) {
  var handler = $.VNImageRequestHandler.alloc.initWithURLOptions(url, $.NSDictionary.dictionary);
  return runRequest(handler);
}

function ocrCGImage(cgImage) {
  if (!cgImage) return "";
  var handler = $.VNImageRequestHandler.alloc.initWithCGImageOptions(cgImage, $.NSDictionary.dictionary);
  return runRequest(handler);
}

function run(argv) {
  if (!argv || argv.length === 0) {
    return JSON.stringify({ ok: false, error: "No input file path supplied." });
  }
  var filePath = argv[0];
  var lower = filePath.toLowerCase();
  var pages = [];
  var url = $.NSURL.fileURLWithPath(filePath);

  try {
    if (lower.endsWith(".pdf")) {
      var pdf = $.PDFDocument.alloc.initWithURL(url);
      if (!pdf || pdf.isNil()) {
        return JSON.stringify({ ok: false, error: "Could not open PDF document." });
      }
      var pageCount = Math.min(pdf.pageCount, 12);
      for (var p = 0; p < pageCount; p++) {
        var page = pdf.pageAtIndex(p);
        if (!page) continue;
        var sel = page.string ? ObjC.unwrap(page.string) : "";
        if (sel && sel.trim().length > 15) {
          pages.push({ page: p + 1, text: sel.trim() });
          continue;
        }
        var bounds = page.boundsForBox($.kPDFDisplayBoxMediaBox);
        var scale = 2.5;
        var w = Math.max(1, Math.round(bounds.size.width * scale));
        var h = Math.max(1, Math.round(bounds.size.height * scale));
        var nsImg = page.thumbnailOfSizeForBox($.NSMakeSize(w, h), $.kPDFDisplayBoxMediaBox);
        if (nsImg) {
          var cg = nsImg.CGImageForProposedRectContextHints(null, null, null);
          var txt = ocrCGImage(cg);
          if (txt && txt.trim().length > 0) pages.push({ page: p + 1, text: txt.trim() });
        }
      }
    } else {
      var text = ocrImageUrl(url);
      if (text && text.trim().length > 0) {
        pages.push({ page: 1, text: text.trim() });
      }
    }
    return JSON.stringify({ ok: true, engine: "apple_vision_layout", pages: pages });
  } catch (e) {
    return JSON.stringify({ ok: false, error: String(e) });
  }
}
