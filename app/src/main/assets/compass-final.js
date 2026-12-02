(function () {
  if (!window.islamIsNative) return;

  // مصدر واحد فقط لاتجاه البوصلة داخل تطبيق أندرويد:
  // حساس الجهاز (Rotation Vector) عبر الجسر الأصلي -> window.onNativeCompass.
  // لا توجد أي مصادر اتجاه أخرى داخل التطبيق (تم تعطيل deviceorientation في صفحة القبلة).
  //
  // ملحوظة مهمة: أيقونة Font Awesome ‏(fa-location-arrow) مرسومة أصلًا باتجاه
  // الشمال الشرقي (45 درجة)، لذلك نعوّض ‎-45°‎ حتى يشير السهم للشمال الحقيقي عند صفر.
  var ARROW_OFFSET = -45;

  window.onNativeCompass = function (heading) {
    var qibla = window.islamQiblaBearing;
    var arrow = document.getElementById('compassArrow');

    if (!arrow ||
        typeof heading !== 'number' || !Number.isFinite(heading) ||
        typeof qibla !== 'number' || !Number.isFinite(qibla)) {
      return;
    }

    var angle = ((qibla - heading + ARROW_OFFSET) % 360 + 360) % 360;
    arrow.style.transform = 'rotate(' + angle + 'deg)';
  };
})();
