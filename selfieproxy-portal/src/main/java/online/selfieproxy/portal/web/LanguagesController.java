package online.selfieproxy.portal.web;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

import jakarta.servlet.http.HttpServletResponse;

import online.selfieproxy.portal.domain.BuiltInLanguages;
import online.selfieproxy.portal.domain.LoginLanguageStore;
import online.selfieproxy.portal.domain.LoginLanguageText;
import online.selfieproxy.portal.domain.LoginLanguages;

/**
 * The "Languages" Settings-menu page: the languages the login pages are shown in, for visitors whose browser
 * prefers them. Those that are part of Selfie Proxy are only listed; the admin can add others. The portal
 * itself is only in English.
 */
@Controller
public class LanguagesController {

	private final LoginLanguageStore store;
	private final BuiltInLanguages builtInLanguages;

	public LanguagesController(LoginLanguageStore store, BuiltInLanguages builtInLanguages) {
		this.builtInLanguages = builtInLanguages;
		this.store = store;
	}

	public record LanguageRow(String code, String name) {
	}

	/** One text to enter, with the English one as an example. */
	public record TextRow(String name, String label, int maxLength, String value, String english) {
	}

	@GetMapping("/languages")
	public String list(Model model) {
		model.addAttribute("languages", store.list().keySet().stream()
				.map(code -> new LanguageRow(code, LoginLanguages.label(code)))
				.toList());
		model.addAttribute("builtIn", builtInLanguages.list());
		return "languages";
	}

	@GetMapping("/languages/new")
	public String newLanguage(Model model) {
		return addForm(model, "", LoginLanguageText.empty(), List.of());
	}

	@PostMapping("/languages/new")
	public String add(@RequestParam(defaultValue = "") String code, @ModelAttribute("text") LoginLanguageText text, Model model) {
		List<String> errors = new ArrayList<>();
		if (!LoginLanguages.isKnown(code)) {
			errors.add("Choose a language.");
		} else if (builtInLanguages.contains(code) || store.find(code) != null) {
			errors.add(LoginLanguages.label(code) + " is already in the list.");
		}
		errors.addAll(text.validate());
		if (!errors.isEmpty()) {
			return addForm(model, code, text, errors);
		}
		store.save(code, text);
		return "redirect:/languages";
	}

	@GetMapping("/languages/{code}/edit")
	public String edit(@PathVariable String code, Model model, HttpServletResponse response) throws IOException {
		return exists(code, response) ? form(model, false, code, store.find(code), List.of()) : null;
	}

	@PostMapping("/languages/{code}/edit")
	public String update(@PathVariable("code") String code, @ModelAttribute("text") LoginLanguageText text, Model model,
			HttpServletResponse response) throws IOException {
		if (!exists(code, response)) {
			return null;
		}
		List<String> errors = text.validate();
		if (!errors.isEmpty()) {
			return form(model, false, code, text, errors);
		}
		store.save(code, text);
		return "redirect:/languages";
	}

	@PostMapping("/languages/{code}/delete")
	public String remove(@PathVariable String code, HttpServletResponse response) throws IOException {
		if (!exists(code, response)) {
			return null;
		}
		store.delete(code);
		return "redirect:/languages";
	}

	private String addForm(Model model, String code, LoginLanguageText text, List<String> errors) {
		Map<String, LoginLanguageText> added = store.list();
		List<LoginLanguages.Language> choices = LoginLanguages.all().stream()
				.filter(language -> !added.containsKey(language.code()) && !builtInLanguages.contains(language.code()))
				.toList();
		model.addAttribute("choices", choices);
		boolean canBeAdded = choices.stream().anyMatch(language -> language.code().equals(code));
		return form(model, true, canBeAdded ? code : "", text, errors);
	}

	private String form(Model model, boolean isNew, String code, LoginLanguageText text, List<String> errors) {
		model.addAttribute("isNew", isNew);
		model.addAttribute("code", code);
		model.addAttribute("languageName", code.isEmpty() ? "" : LoginLanguages.label(code));
		model.addAttribute("rows", LoginLanguageText.fields().stream()
				.map(field -> new TextRow(field.name(), field.label(), field.maxLength(), field.of(text),
						field.of(LoginLanguageText.ENGLISH)))
				.toList());
		model.addAttribute("errors", errors);
		return "edit-language";
	}

	private boolean exists(String code, HttpServletResponse response) throws IOException {
		if (store.find(code) == null) {
			response.sendError(HttpServletResponse.SC_NOT_FOUND, "Unknown language.");
			return false;
		}
		return true;
	}
}
