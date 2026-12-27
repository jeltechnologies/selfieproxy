(function () {
	"use strict";

	var EYE_ICON = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M1 12s4-8 11-8 11 8 11 8-4 8-11 8-11-8-11-8z"></path><circle cx="12" cy="12" r="3"></circle></svg>';
	var EYE_OFF_ICON = '<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="M17.94 17.94A10.94 10.94 0 0 1 12 20c-7 0-11-8-11-8a18.5 18.5 0 0 1 5.06-5.94M9.9 4.24A9.12 9.12 0 0 1 12 4c7 0 11 8 11 8a18.5 18.5 0 0 1-2.16 3.19m-6.72-1.07a3 3 0 1 1-4.24-4.24"></path><line x1="1" y1="1" x2="23" y2="23"></line></svg>';

	var form = document.querySelector(".program-form");

	function softwareType() {
		return form.querySelector("input[name=softwareType]:checked").value;
	}

	function showFields() {
		var type = softwareType();
		document.querySelectorAll("[data-field]").forEach(function (element) {
			element.hidden = type === (element.dataset.field === "user" ? "SERVICE" : "BROWSER");
		});
	}
	form.querySelectorAll("input[name=softwareType]").forEach(function (radio) {
		radio.addEventListener("change", showFields);
	});
	// The fields only have their old values again after this event.
	form.addEventListener("reset", function () {
		setTimeout(function () {
			showFields();
			updateNamePlaceholder();
			reveal(false);
		});
	});
	showFields();

	// Without a name, the login page shows the client ID.
	var clientId = document.getElementById("clientId");
	function updateNamePlaceholder() {
		document.getElementById("loginPageName").placeholder = clientId.value.trim();
	}
	clientId.addEventListener("input", updateNamePlaceholder);
	updateNamePlaceholder();

	var urls = document.getElementById("connection-urls-overlay");
	document.getElementById("connection-urls-button").addEventListener("click", function () {
		urls.style.display = "flex";
		document.getElementById("close-connection-urls").focus();
	});
	document.getElementById("close-connection-urls").addEventListener("click", function () {
		urls.style.display = "none";
	});

	/** At least one row always stays, and keeps the id that the label is for. */
	function bindAddressList(list) {
		var first = list.querySelector("input");
		var id = first.id;
		var original = Array.from(list.querySelectorAll(".address-row")).map(function (row) {
			return row.cloneNode(true);
		});

		function update() {
			var rows = list.querySelectorAll(".address-row");
			rows.forEach(function (row, index) {
				row.querySelector("input").id = index === 0 ? id : "";
				row.querySelector(".remove-address").hidden = rows.length === 1;
			});
		}

		list.addEventListener("click", function (event) {
			if (event.target.classList.contains("add-address")) {
				var row = list.querySelector(".address-row").cloneNode(true);
				var input = row.querySelector("input");
				input.removeAttribute("value");
				input.value = "";
				list.insertBefore(row, event.target);
				update();
				input.focus();
			} else if (event.target.classList.contains("remove-address")) {
				event.target.closest(".address-row").remove();
				update();
			}
		});
		form.addEventListener("reset", function () {
			list.querySelectorAll(".address-row").forEach(function (row) {
				row.remove();
			});
			original.forEach(function (row) {
				list.insertBefore(row.cloneNode(true), list.querySelector(".add-address"));
			});
			update();
		});
		update();
	}
	document.querySelectorAll(".address-list").forEach(bindAddressList);

	var secret = document.getElementById("secret");

	/** Only for fields that are shown: the browser can't point at a hidden one, and would block the form without a message. */
	function updateRequired() {
		secret.required = secret.dataset.mandatory === "true" && !secret.closest("[data-field]").hidden;
		var addresses = Array.from(document.querySelectorAll("input[name=redirectUris]"));
		addresses[0].required = softwareType() !== "SERVICE" && addresses.every(function (input) {
			return input.value.trim() === "";
		});
	}
	// Runs before the browser checks the form, also when Enter is pressed in a field.
	form.querySelectorAll("button[type=submit]").forEach(function (button) {
		button.addEventListener("click", updateRequired);
	});
	var toggle = document.getElementById("secret-toggle");

	// The stored secret is only fetched when it is shown or copied, and never put in the field if something was typed there.
	function currentSecret() {
		if (secret.value !== "" || !secret.dataset.url) {
			return Promise.resolve(secret.value);
		}
		return fetch(secret.dataset.url, { cache: "no-store" }).then(function (response) {
			return response.ok && !response.redirected ? response.text() : "";
		});
	}

	function reveal(revealed) {
		secret.type = revealed ? "text" : "password";
		toggle.innerHTML = revealed ? EYE_OFF_ICON : EYE_ICON;
		var label = revealed ? "Hide secret" : "Show secret";
		toggle.title = label;
		toggle.setAttribute("aria-label", label);
	}

	toggle.addEventListener("click", function () {
		if (secret.type === "text") {
			reveal(false);
			return;
		}
		currentSecret().then(function (value) {
			if (secret.value === "") secret.value = value;
			reveal(true);
		});
	});

	document.getElementById("secret-generate").addEventListener("click", function () {
		var bytes = crypto.getRandomValues(new Uint8Array(32));
		secret.value = btoa(String.fromCharCode.apply(null, bytes)).replace(/\+/g, "-").replace(/\//g, "_").replace(/=/g, "");
		reveal(true);
	});

	document.querySelectorAll("[data-copy]").forEach(function (button) {
		button.addEventListener("click", function () {
			var value = button.dataset.copy === "secret" ? currentSecret()
				: Promise.resolve(document.getElementById(button.dataset.copy).value);
			value.then(function (text) {
				return text === "" ? null : navigator.clipboard.writeText(text).then(function () {
					var original = button.title;
					button.title = "Copied!";
					setTimeout(function () {
						button.title = original;
					}, 1500);
				});
			});
		});
	});
})();
