// Runs before the page paints so the chosen theme never flashes. Light is the default; the OS setting is ignored.
(function () {
  var t = "light";
  try { if (localStorage.getItem("adera-dev-theme") === "dark") t = "dark"; } catch (e) {}
  document.documentElement.setAttribute("data-theme", t);
})();
