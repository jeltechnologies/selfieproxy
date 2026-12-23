(function () {
	"use strict";

	var form = document.getElementById("language-form");
	var codeInput = document.getElementById("code");
	var languageButton = document.getElementById("language-button");
	var overlay = document.getElementById("language-overlay");
	var search = document.getElementById("language-search");
	var list = document.getElementById("language-list");
	var none = document.getElementById("language-none");
	var options = Array.from(list.querySelectorAll(".language-option"));

	// So that "Francais" finds "français".
	function plain(value) {
		return value.normalize("NFD").replace(/[\u0300-\u036f]/g, "").toLowerCase();
	}

	function filter() {
		var wanted = plain(search.value.trim());
		var found = 0;
		options.forEach(function (option) {
			option.hidden = !(plain(option.textContent).includes(wanted) || option.dataset.code.toLowerCase().startsWith(wanted));
			if (!option.hidden) found++;
		});
		none.hidden = found > 0;
	}

	function open() {
		options.forEach(function (option) {
			option.classList.toggle("selected", option.dataset.code === codeInput.value);
		});
		search.value = "";
		filter();
		overlay.classList.add("overlay-open");
		list.scrollTop = 0;
		search.focus();
	}

	function close() {
		overlay.classList.remove("overlay-open");
		languageButton.focus();
	}

	function choose(option) {
		codeInput.value = option.dataset.code;
		languageButton.textContent = option.textContent;
		close();
	}

	languageButton.addEventListener("click", open);
	document.getElementById("language-cancel").addEventListener("click", close);
	search.addEventListener("input", filter);
	search.addEventListener("keydown", function (event) {
		if (event.key !== "Enter") return;
		event.preventDefault();
		var first = list.querySelector(".language-option:not([hidden])");
		if (first && search.value.trim()) choose(first);
	});
	overlay.addEventListener("keydown", function (event) {
		if (event.key === "Escape") close();
	});
	overlay.addEventListener("click", function (event) {
		if (event.target === overlay) close();
	});
	options.forEach(function (option) {
		option.addEventListener("click", function () { choose(option); });
	});

	// A hidden field can't be required, so ask for the language instead of losing the typed texts to an error.
	form.addEventListener("submit", function (event) {
		if (codeInput.value) return;
		event.preventDefault();
		open();
	});
})();
