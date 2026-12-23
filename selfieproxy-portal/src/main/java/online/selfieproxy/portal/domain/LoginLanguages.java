package online.selfieproxy.portal.domain;

import java.util.List;

/**
 * The languages that can be added for the login pages (LoginLanguageStore), except those that are
 * already part of Selfie Proxy (BuiltInLanguages): the ones Chrome lets its users choose from
 * (kAcceptLanguageList in Chromium's ui/base/l10n/chromium_language_matcher.cc), by English name.
 */
public final class LoginLanguages {

	/** nativeName is empty if it is the same as the English name. */
	public record Language(String code, String englishName, String nativeName) {

		public String label() {
			return nativeName.isEmpty() ? englishName : englishName + " - " + nativeName;
		}
	}

	private static final String LANGUAGES = """
			af|Afrikaans|
			ak|Akan|
			sq|Albanian|shqip
			am|Amharic|አማርኛ
			ar|Arabic|العربية
			an|Aragonese|aragonés
			hy|Armenian|հայերեն
			as|Assamese|অসমীয়া
			ast|Asturian|asturianu
			ay|Aymara|Aymar aru
			az|Azerbaijani|azərbaycan
			bm|Bambara|bamanakan
			eu|Basque|euskara
			be|Belarusian|беларуская
			bn|Bengali|বাংলা
			bho|Bhojpuri|भोजपुरी
			bs|Bosnian|bosanski
			br|Breton|brezhoneg
			bg|Bulgarian|български
			my|Burmese|မြန်မာ
			ca|Catalan|català
			ceb|Cebuano|
			ckb|Central Kurdish|کوردیی ناوەندی
			chr|Cherokee|ᏣᎳᎩ
			zh|Chinese|中文
			zh-CN|Chinese (China)|中文 (中国)
			zh-HK|Chinese (Hong Kong)|中文 (香港)
			zh-TW|Chinese (Taiwan)|中文 (台灣)
			co|Corsican|corsu
			hr|Croatian|hrvatski
			cs|Czech|čeština
			da|Danish|dansk
			dv|Divehi|ދިވެހިބަސް
			doi|Dogri|डोगरी
			nl|Dutch|Nederlands
			en|English|
			en-AU|English (Australia)|
			en-CA|English (Canada)|
			en-IN|English (India)|
			en-IE|English (Ireland)|
			en-NZ|English (New Zealand)|
			en-ZA|English (South Africa)|
			en-GB|English (United Kingdom)|
			en-GB-oxendict|English (United Kingdom, Oxford spelling)|
			en-US|English (United States)|
			eo|Esperanto|
			et|Estonian|eesti
			ee|Ewe|eʋegbe
			fo|Faroese|føroyskt
			fil|Filipino|
			fi|Finnish|suomi
			fr|French|français
			fr-CA|French (Canada)|français (Canada)
			fr-FR|French (France)|français (France)
			fr-CH|French (Switzerland)|français (Suisse)
			gl|Galician|galego
			lg|Ganda|Luganda
			ka|Georgian|ქართული
			de|German|Deutsch
			de-AT|German (Austria)|Deutsch (Österreich)
			de-DE|German (Germany)|Deutsch (Deutschland)
			de-LI|German (Liechtenstein)|Deutsch (Liechtenstein)
			de-CH|German (Switzerland)|Deutsch (Schweiz)
			el|Greek|Ελληνικά
			gn|Guarani|avañe’ẽ
			gu|Gujarati|ગુજરાતી
			ht|Haitian Creole|Kreyòl Ayisyen
			ha|Hausa|
			haw|Hawaiian|ʻŌlelo Hawaiʻi
			he|Hebrew|עברית
			hi|Hindi|हिन्दी
			hmn|Hmong|Hmoob
			hu|Hungarian|magyar
			is|Icelandic|íslenska
			ig|Igbo|
			ilo|Ilocano|Ilokano
			id|Indonesian|Bahasa Indonesia
			ia|Interlingua|interlingua
			ga|Irish|Gaeilge
			it|Italian|italiano
			it-IT|Italian (Italy)|italiano (Italia)
			it-CH|Italian (Switzerland)|italiano (Svizzera)
			ja|Japanese|日本語
			jv|Javanese|Basa Jawa
			kn|Kannada|ಕನ್ನಡ
			kk|Kazakh|қазақ тілі
			km|Khmer|ខ្មែរ
			rw|Kinyarwanda|Ikinyarwanda
			kok|Konkani|कोंकणी
			ko|Korean|한국어
			kri|Krio|
			ku|Kurdish|kurdî (kurmancî)
			ky|Kyrgyz|кыргызча
			lo|Lao|ລາວ
			la|Latin|Latina
			lv|Latvian|latviešu
			ln|Lingala|lingála
			lt|Lithuanian|lietuvių
			lb|Luxembourgish|Lëtzebuergesch
			mk|Macedonian|македонски
			mai|Maithili|मैथिली
			mg|Malagasy|
			ms|Malay|Bahasa Melayu
			ml|Malayalam|മലയാളം
			mt|Maltese|Malti
			mni-Mtei|Manipuri (Meitei Mayek)|ꯃꯤꯇꯩꯂꯣꯟ (ꯃꯤꯇꯩ ꯃꯌꯦꯛ)
			mr|Marathi|मराठी
			lus|Mizo|Mizo ṭawng
			mn|Mongolian|монгол
			mi|Māori|te reo Māori
			ne|Nepali|नेपाली
			nso|Northern Sotho|Sesotho sa Leboa
			no|Norwegian|norsk
			nb|Norwegian Bokmål|norsk bokmål
			nn|Norwegian Nynorsk|norsk nynorsk
			ny|Nyanja|Chinyanja
			oc|Occitan|occitan
			or|Odia|ଓଡ଼ିଆ
			om|Oromo|Oromoo
			ps|Pashto|پښتو
			fa|Persian|فارسی
			pl|Polish|polski
			pt|Portuguese|português
			pt-BR|Portuguese (Brazil)|português (Brasil)
			pt-PT|Portuguese (Portugal)|português (Portugal)
			pa|Punjabi|ਪੰਜਾਬੀ
			qu|Quechua|Runasimi
			ro|Romanian|română
			ro-MD|Romanian (Moldova)|română (Republica Moldova)
			rm|Romansh|rumantsch
			ru|Russian|русский
			sm|Samoan|Gagana faʻa Sāmoa
			sa|Sanskrit|संस्कृत भाषा
			gd|Scottish Gaelic|Gàidhlig
			sr|Serbian|српски
			sh|Serbo-Croatian|srpskohrvatski
			sn|Shona|chiShona
			sd|Sindhi|سنڌي
			si|Sinhala|සිංහල
			sk|Slovak|slovenčina
			sl|Slovenian|slovenščina
			so|Somali|Soomaali
			st|Southern Sotho|Sesotho
			es|Spanish|español
			es-AR|Spanish (Argentina)|español (Argentina)
			es-CL|Spanish (Chile)|español (Chile)
			es-CO|Spanish (Colombia)|español (Colombia)
			es-CR|Spanish (Costa Rica)|español (Costa Rica)
			es-HN|Spanish (Honduras)|español (Honduras)
			es-419|Spanish (Latin America)|español (Latinoamérica)
			es-MX|Spanish (Mexico)|español (México)
			es-PE|Spanish (Peru)|español (Perú)
			es-ES|Spanish (Spain)|español (España)
			es-US|Spanish (United States)|español (Estados Unidos)
			es-UY|Spanish (Uruguay)|español (Uruguay)
			es-VE|Spanish (Venezuela)|español (Venezuela)
			su|Sundanese|Basa Sunda
			sw|Swahili|Kiswahili
			sv|Swedish|svenska
			tg|Tajik|тоҷикӣ
			ta|Tamil|தமிழ்
			tt|Tatar|татар
			te|Telugu|తెలుగు
			th|Thai|ไทย
			ti|Tigrinya|ትግርኛ
			to|Tongan|lea fakatonga
			ts|Tsonga|Xitsonga
			tn|Tswana|Setswana
			tr|Turkish|Türkçe
			tk|Turkmen|türkmen dili
			uk|Ukrainian|українська
			ur|Urdu|اردو
			ug|Uyghur|ئۇيغۇرچە
			uz|Uzbek|o‘zbek
			vi|Vietnamese|Tiếng Việt
			wa|Walloon|walon
			cy|Welsh|Cymraeg
			fy|Western Frisian|Frysk
			wo|Wolof|
			xh|Xhosa|IsiXhosa
			yi|Yiddish|ייִדיש
			yo|Yoruba|Èdè Yorùbá
			zu|Zulu|isiZulu
			""";

	private static final List<Language> ALL = LANGUAGES.lines()
			.map(line -> line.split("\\|", -1))
			.map(parts -> new Language(parts[0], parts[1], parts[2]))
			.toList();

	private LoginLanguages() {
	}

	public static List<Language> all() {
		return ALL;
	}

	public static boolean isKnown(String code) {
		return ALL.stream().anyMatch(language -> language.code().equals(code));
	}

	/** The code itself if it isn't known. */
	public static String label(String code) {
		return ALL.stream().filter(language -> language.code().equals(code)).map(Language::label).findFirst().orElse(code);
	}
}
