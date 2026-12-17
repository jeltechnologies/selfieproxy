(function () {
	"use strict";

	var EYE_ICON = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M1 12s4-8 11-8 11 8 11 8-4 8-11 8-11-8-11-8z"></path><circle cx="12" cy="12" r="3"></circle></svg>';
	var EYE_OFF_ICON = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M17.94 17.94A10.94 10.94 0 0 1 12 20c-7 0-11-8-11-8a18.5 18.5 0 0 1 5.06-5.94M9.9 4.24A9.12 9.12 0 0 1 12 4c7 0 11 8 11 8a18.5 18.5 0 0 1-2.16 3.19m-6.72-1.07a3 3 0 1 1-4.24-4.24"></path><line x1="1" y1="1" x2="23" y2="23"></line></svg>';

	document.querySelectorAll(".password-toggle").forEach(function (toggle) {
		var input = document.getElementById(toggle.dataset.for);
		if (!input) return;
		toggle.addEventListener("click", function () {
			var revealed = input.type === "text";
			input.type = revealed ? "password" : "text";
			toggle.innerHTML = revealed ? EYE_ICON : EYE_OFF_ICON;
			var label = revealed ? "Show password" : "Hide password";
			toggle.title = label;
			toggle.setAttribute("aria-label", label);
		});
	});

	function pad(n) {
		return (n < 10 ? "0" : "") + n;
	}

	document.querySelectorAll("time.local-time").forEach(function (el) {
		var date = new Date(el.getAttribute("datetime"));
		if (isNaN(date)) return;
		el.textContent = date.getFullYear() + "-" + pad(date.getMonth() + 1) + "-" + pad(date.getDate())
			+ " " + pad(date.getHours()) + ":" + pad(date.getMinutes());
		el.title = el.getAttribute("datetime");
	});

	var removeButton = document.getElementById("remove-button");
	var overlay = document.getElementById("confirm-overlay");
	var confirmRemove = document.getElementById("confirm-remove");
	var cancelRemove = document.getElementById("cancel-remove");
	var deleteForm = document.getElementById("delete-form");

	if (removeButton) {
		removeButton.addEventListener("click", function () {
			overlay.style.display = "flex";
		});
		cancelRemove.addEventListener("click", function () {
			overlay.style.display = "none";
		});
		confirmRemove.addEventListener("click", function () {
			deleteForm.submit();
		});
	}
})();
