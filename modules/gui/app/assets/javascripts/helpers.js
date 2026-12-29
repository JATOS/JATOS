export {
    getLocalTimeSimple,
    getLocalTimeDataTables,
    getDateTimeYYYYMMDDHHmmss,
    cloneTemplate,
    clearForm,
    disableForm,
    modalPending,
    scheduleModalRecovery,
    hideModal,
    setButtonWidthToMax,
    isJson,
    ajaxErrorMessage,
    getWorkerTypeNames,
    getWorkerTypeUIName,
    getAuthMethodText,
    getUserRoleText,
    generateOrcidLink,
    generateFullUserString,
    generateMembersHtml,
    getOidcLogoUrl,
    getOrcidLogoUrl,
    getSramLogoUrl,
    getConextLogoUrl,
    escapeHtml,
    trimTextWithThreeDots,
    getTheme,
    activateTooltips,
    activateTooltipsOnDataTablesDropdowns,
    activatePopovers,
    generateModalSubtitles,
    triggerButtonByEnter,
    getDataFromDataTableRow,
    decodeHtmlEntities,
    encodeHtmlEntities,
    humanReadableByteCount,
    getCurrentQuotasAsString
};

const isDesktopDevice = matchMedia("(pointer: fine)").matches && Math.min(screen.width, screen.height) >= 768;

const browsersLocale = (navigator.languages && navigator.languages.length) ? navigator.languages[0] : navigator.language;

const locale = window.common.locale ? window.common.locale : browsersLocale;

// Returns IANA timezone identifier that the browser uses
const timezone = Intl.DateTimeFormat().resolvedOptions().timeZone;

// Returns the timezone abbreviation
const timezoneAbbr = /.*\s(.+)/.exec((new Date()).toLocaleDateString(navigator.language, { timeZoneName:'short' }))[1];

/**
 * Returns the data-time for the given timestamp using the set locale
 *
 * @param {number} timestamp - Timestamp to be rendered as date-time
 */
function getLocalTimeSimple(timestamp) {
    return new Date(timestamp).toLocaleString(locale);
}

/**
 * Used in DataTables tables. If type is 'sort' it just returns the given timestamp. In any other case it returns
 * HTML with the date-time of the timestamp in the set locale and a tooltip.
 *
 * @param {number} timestamp - Timestamp to be rendered as date-time
 * @param {string} type - DataTables type
 */
function getLocalTimeDataTables(timestamp, type) {
    const date = new Date(timestamp);
    if (type === 'sort') return timestamp;
    // date.toISOString throws an error if timestamp is undefined
    if (type === 'filter') return Number.isNaN(date.getTime()) ? '' : date.toISOString();
    return timestamp
        ? `<span class="no-info-icon" data-bs-tooltip="in local time ${timezoneAbbr} (${timezone}), with locale '${locale}'">${date.toLocaleString(locale)}</span>`
        : '<span class="text-body text-opacity-50">never</span>';
}

/**
 * Returns the current date-time in the format 'YYYYMMDDHHmmss', good for use in filenames
 */
function getDateTimeYYYYMMDDHHmmss() {
    return new Date().toISOString().replaceAll(/\.\d{3}Z/g, "").replaceAll(/[:\-T\.]/g, "");
}

/**
 * Returns a jQuery collection of fresh copies of all top-level elements in an HTML template.
 *
 * @param {string} templateId - Template ID without the leading #.
 */
function cloneTemplate(templateId) {
    return $(document.getElementById(templateId).content.children).clone();
}

/**
 * Clears the given HTML form element (e.g. input, textarea), removes 'disabled' and 'checked' properties.
 *
 * @param {string} selector - Selector of the form element
 */
function clearForm(selector) {
    $(selector + " :is(input[type=text], input[type=password], textarea)").val("");
    $(selector + " input[type=checkbox]").removeAttr('checked').prop('checked', false);
    $(selector + " input[type=radio]").removeAttr('selected').prop('checked', false);
    $(selector + " :is(input, textarea, button)").prop('disabled', false);
}

/**
 * Disables elements of a HTML form element, e.g. input, textarea.
 *
 * @param {string} selector - Selector of the form element
 * @param {boolean} [value=true] - If true, the elements are disabled. If false, they are enabled.
 */
function disableForm(selector, value = true) {
    $(selector).find("input, textarea, .slider, .ace_editor").not(":input[type=reset]").attr("disabled", value);
}

/**
 * Keep a modal open during a request. Call the returned function before hiding it
 * or showing an error. Controls that were already disabled stay disabled.
 */
function modalPending(button, label) {
    const modal = button.closest(".modal");
    const controls = modal.find(":input:enabled");
    const contents = button.contents().detach();
    const preventHide = event => event.preventDefault();
    modal.on("hide.bs.modal", preventHide);
    controls.prop("disabled", true);
    button.text(label);
    const clearRecovery = scheduleModalRecovery(modal);

    return () => {
        clearRecovery();
        modal.off("hide.bs.modal", preventHide);
        controls.prop("disabled", false);
        button.empty().append(contents);
    };
}

const RECOVERY_DELAY_MS = 30_000;

// Offer a way out without cancelling the request or enabling a duplicate submission.
function scheduleModalRecovery(modal) {
    let warning;
    const timer = setTimeout(() => {
        warning = $(`<div class="alert alert-warning mt-3 mb-0">
            <strong>This operation is taking longer than expected.</strong>
            <p class="my-2">You can keep waiting or reload the page. Reloading will discard unsaved form input.
                The operation may still finish on the server. Check whether it succeeded before trying again.</p>
            <button type="button" class="btn btn-outline-dark btn-sm">Reload page</button>
        </div>`);
        warning.find("button").on("click", () => window.location.reload())
            .on("keydown", event => event.stopPropagation());
        modal.find(".modal-body").first().append(warning);
        warning[0].scrollIntoView({block: "nearest"});
    }, RECOVERY_DELAY_MS);

    return () => {
        clearTimeout(timer);
        warning?.remove();
    };
}

// Wait for Bootstrap to remove the backdrop before the browser can cache this page.
function hideModal(modal, url) {
    // Bootstrap ignores hide() while the opening animation is still running.
    const hide = () => modal.modal("hide");
    modal.one("shown.bs.modal", hide);
    modal.one("hidden.bs.modal", () => {
        modal.off("shown.bs.modal", hide);
        if (url) window.location.href = url;
    });
    hide();
}

/**
 * Adjust the width of every button to the widest one
 *
 * @param {string} selector - Selector of a parent element containing all buttons
 */
function setButtonWidthToMax(selector) {
    let maxWidth = 0;
    $(selector).each(function() {
        const width = $(this).width();
        if (width > maxWidth) {
            maxWidth = width;
        }
    });
    $(selector).each(function() {
        $(this).width(maxWidth);
    });
}

/**
 * Checks if the given string is of JSON format.
 */
function isJson(string) {
    try {
        $.parseJSON(string);
        return true;
    } catch(error) {
        return false;
    }
}

/**
 * Proxy error pages can arrive as HTML, sometimes with a plain-text content type.
 */
function ajaxErrorMessage(response, fallback) {
    const body = response?.responseText?.trim();
    const contentType = response?.getResponseHeader("Content-Type")?.split(";", 1)[0].trim().toLowerCase();
    const isHtml = contentType === "text/html" || contentType === "application/xhtml+xml"
        || /^<(?:!doctype\b|!--|\?xml\b|[a-z][\w:-]*(?=[\s/>]))/i.test(body || "");
    if (!isHtml) {
        const message = response?.responseJSON?.error?.message;
        if (typeof message === "string" && message.trim()) return message;

        const isJson = response?.responseJSON !== undefined || /[+/]json$/.test(contentType || "");
        if (body && !isJson) return body;
    }

    const status = response?.status;
    switch (status) {
        case 413:
            return "The request is too large (HTTP 413). If you're uploading a file, try a smaller one.";
        case 429:
            return "Too many requests (HTTP 429). Please wait before trying again.";
        case 502:
        case 503:
            return `The service is temporarily unavailable (HTTP ${status}). Please try again later.`;
        case 504:
            return "The server took too long to respond (HTTP 504). Please try again later.";
        default:
            return status >= 400 ? `${fallback.replace(/\.$/, "")} (HTTP ${status}).` : fallback;
    }
}

/**
 * Returns a map object with all JATOS worker types mapped to their GUI names
 */
function getWorkerTypeNames() {
    return {
        "Jatos": "Jatos",
        "PersonalSingle": "Personal Single",
        "PersonalMultiple": "Personal Multiple",
        "GeneralSingle": "General Single",
        "GeneralMultiple": "General Multiple",
        "MTSandbox": "MTurk Sandbox",
        "MT": "MTurk"
    }
}

/**
 * Returns the UI worker type name for a given JATOS worker type
 */
function getWorkerTypeUIName(workerType) {
    return getWorkerTypeNames()[workerType];
}

/**
 * Returns the GUI name of the authentication method (of a user)
 *
 * @param {string} authMethod - Authentication method used for the user
 */
function getAuthMethodText(authMethod) {
    switch(authMethod) {
        case "DB": return "local";
        case "LDAP": return "LDAP";
        case "OAUTH_GOOGLE": return "Google";
        case "OIDC": return "OIDC";
        case "ORCID": return "ORCID";
        case "SRAM": return "SRAM";
        case "CONEXT": return "CONEXT";
        default: return authMethod;
    }
}

/**
 * Returns the GUI name of the user role
 *
 * @param {string} role - User role
 */
function getUserRoleText(role) {
    switch(role) {
        case "VIEWER": return "Viewer";
        case "USER": return "User";
        case "ADMIN": return "Admin";
        case "SUPERUSER": return "Superuser";
        case "STUDY_MANAGER": return "Study Manager";
        default: return role;
    }
}

/**
 * Generates a HTML link for an ORCID user including ORCID logo
 *
 * @param {string} orcid - User's ORCID ID
 */
function generateOrcidLink(orcid) {
    return `<a href="https://orcid.org/${escapeHtml(encodeURIComponent(orcid))}" target="_blank" class="text-nowrap"><img class="me-1" src="${window.routes.assets("lib/jatos-gui/images/ORCIDiD_iconvector.svg")}" alt="ORCID logo" width="16" height="16"/>${escapeHtml(orcid)}</a>`;
}

/**
 * Generates HTML containing the name and username and if it is an ORCID user, the ORCID link.
 *
 * @param {string} name - Name of the user
 * @param {string} username - Username of the user
 * @param {string} authMethod - Authentication method of the user
 */
function generateFullUserString(name, username, authMethod) {
    if (authMethod === "ORCID") {
        return `${escapeHtml(name)} (${generateOrcidLink(username)})`;
    } else {
        return `${escapeHtml(name)} (${escapeHtml(username)})`;
    }
}

/**
 * Generates HTML that shows the members of a study, either as single line, or as a list, or as 'Show All' button with a Popover
 *
 * @param {string[]} members - Array of usernames
 */
function generateMembersHtml(members, options = {}) {
    const memberHtml = member => {
        const ownerBadge = member.username === options.ownerUsername
            ? ' <span class="badge bg-secondary no-info-icon">Owner</span>' : '';
        return generateFullUserString(member.name, member.username, member.authMethod) + ownerBadge;
    };
    if (members.length === 1) {
        const m = members[0];
        return memberHtml(m);
    } else if (members.length < 4 ) {
        // Show the users in a list
        const memberList = members.map((m) => `<li>${memberHtml(m)}</li>`).join("");
        return `<ol class="mb-0 ps-3">${memberList}</ol>`;
    } else {
        // Show a popover with the users. You still have to activate the popovers with activatePopovers()
        const memberList = members.map((m) => `<li>${memberHtml(m)}</li>`).join("");
        const membersHtml = `<b>This study has ${members.length} member users</b>:<ol class="mb-0">${memberList}</ol>`;
        return`<button class="btn btn-nav btn-sm" type="button" data-bs-toggle="popover" data-bs-trigger="focus" data-bs-container="body" data-bs-html="true" data-bs-content="${escapeHtml(membersHtml)}">Show All</button>`;
    }
}

/**
 * Little helper function. The URL to the OIDC logo (e.g. displayed on the signin page) can be determined in the
 * jatos.conf. If the set URL is an external one and contains an 'http', just return the URL. If the set URL is an
 * internal one, we add the JATOS URL base path.
 */
function getOidcLogoUrl() {
    if (window.common.oidcSigninButtonLogoUrl.includes("http")) {
        return window.common.oidcSigninButtonLogoUrl;
    } else {
        return window.common.jatosUrlBasePath + window.common.oidcSigninButtonLogoUrl;
    }
}

/**
 * Little helper function. The URL to the ORCID logo (e.g. displayed on the signin page) can be determined in the
 * jatos.conf. If the set URL is an external one and contains an 'http', just return the URL. If the set URL is an
 * internal one, we add the JATOS URL base path.
 */
function getOrcidLogoUrl() {
    if (window.common.orcidSigninButtonLogoUrl.includes("http")) {
        return window.common.orcidSigninButtonLogoUrl;
    } else {
        return window.common.jatosUrlBasePath + window.common.orcidSigninButtonLogoUrl;
    }
}

/**
 * Little helper function. The URL to the Surf SRAM logo (e.g. displayed on the signin page) can be determined in the
 * jatos.conf. If the set URL is an external one and contains an 'http', just return the URL. If the set URL is an
 * internal one, we add the JATOS URL base path.
 */
function getSramLogoUrl() {
    if (window.common.sramSigninButtonLogoUrl.includes("http")) {
        return window.common.sramSigninButtonLogoUrl;
    } else {
        return window.common.jatosUrlBasePath + window.common.sramSigninButtonLogoUrl;
    }
}

/**
 * Little helper function. The URL to the Surf CONEXT logo (e.g. displayed on the signin page) can be determined in the
 * jatos.conf. If the set URL is an external one and contains an 'http', just return the URL. If the set URL is an
 * internal one, we add the JATOS URL base path.
 */
function getConextLogoUrl() {
    if (window.common.conextSigninButtonLogoUrl.includes("http")) {
        return window.common.conextSigninButtonLogoUrl;
    } else {
        return window.common.jatosUrlBasePath + window.common.conextSigninButtonLogoUrl;
    }
}

/**
 * Escape some HTML characters from the given string for use in tooltips
 */
function escapeHtml(str) {
    return str.replaceAll('&', '&amp;')
            .replaceAll('<', '&lt;')
            .replaceAll('>', '&gt;')
            .replaceAll('"', '&quot;')
            .replaceAll("'", '&#039;');
}

/**
 * Trims the given text if it exceeds a certain length and adds '...' to the end
 *
 * @param {string} text - Text to be trimmed
 * @param {number} length - Max. length of text (including the '...')
 */
function trimTextWithThreeDots(text, length) {
     return text.length > length ? text.substring(0, length - 3) + "..." : text;
}

/**
 * Returns the color theme, either 'dark' or 'light'. The original theme as stored by colorThemeToggler.js in
 * the 'data-bs-theme' attribute of the document element can be 'dark', 'light', or 'system'. If the original theme is
 * set to 'system' it queries the 'prefers-color-scheme' of the browser. If the browser does not have one it returns
 * 'light'.
 */
function getTheme() {
    const theme = document.documentElement.getAttribute('data-bs-theme');
    if (theme === 'system') {
        return window.matchMedia('(prefers-color-scheme: dark)').matches ? "dark" : "light";
    } else {
        return theme;
    }
}

/**
 * Activates Bootstrap 5 tooltips. Elements with tooltips need to have at least the attribute 'data-bs-tooltip' defining
 * the tooltip content. We don't use the default Bootstrap attributes, data-bs-toggle="tooltip" and data-bs-title,
 * because 1) we want to avoid clashes with other features, e.g. popovers using the same attribute, 2) we want to have
 * the possibility to not activate them at all on devices with touch screens, and 3) DataTables sometimes (e.g. with
 * Dropdowns) activates them automatically - something we don't want all the time. Most importantly, this function adds
 * the 'data-bs-title' with the content of 'data-bs-tooltip'. Then it adds several tooltips config attributes (if not
 * set already): 'data-bs-delay', 'data-bs-trigger' ('hover' only - no 'focus'), and 'data-bs-container'.
 *
 * @param {string|Object} [parent] - Optional. Either a jQuery selector string or an jQuery element specifying a parent
 *          element containing the elements with tooltips to be activated. If not set, all tooltips in a document will be
 *          activated.
 */
function activateTooltips(parent) {
    if (!isDesktopDevice) return;

    let $elements;
    if (!parent) {
        $elements = $('[data-bs-tooltip]');
    } else if (parent instanceof jQuery) {
        $elements = parent.find('[data-bs-tooltip]');
    } else if (typeof parent === 'string' || parent instanceof String) {
        $elements = $(`${parent} [data-bs-tooltip]`);
    }
    $elements.each(function() {
        const title = $(this).attr('data-bs-tooltip');
        if (!title) {
            console.warn("Element has attribute 'data-bs-tooltip' without content");
            return;
        }
        $(this).attr('data-bs-title', title);

        // Add our default attributes if they aren't already set
        if (!$(this).is('[data-bs-delay]')) $(this).attr('data-bs-delay', '{"show":1500, "hide":150}');
        if (!$(this).is('[data-bs-trigger]')) $(this).attr('data-bs-trigger', 'hover');
        if (!$(this).is('[data-bs-container]')) $(this).attr('data-bs-container', 'body');
        if (!$(this).is('[data-bs-sanitize]')) $(this).attr('data-bs-sanitize', 'false');

        new bootstrap.Tooltip(this);
    });
}

/**
 * Hack to activate tooltips on dropdowns that are dynamically generated by DataTables
 *
 * @param {object} dataTable - DataTables object
 */
function activateTooltipsOnDataTablesDropdowns(dataTable) {
    if (!isDesktopDevice) return;

    dataTable.on('buttons-action', function (e, buttonApi, dataTable, node) {
        if ($(node).hasClass("dropdown-toggle")) {
            activateTooltips($(node).siblings('.dt-button-collection'));
        }
    });
}

/**
 * Activates Bootstrap 5 popovers.
 *
 * @param {string} [parent] - A selector string specifying a parent element containing the elements with the
 *          popovers to be activated. If not set all tooltips in document will be activated.
 */
function activatePopovers(parent) {
    const selector = parent ? `${parent} [data-bs-toggle="popover"]` : '[data-bs-toggle="popover"]';
    const popoverTriggerList = document.querySelectorAll(selector);
    [...popoverTriggerList].map(popoverTriggerEl => new bootstrap.Popover(popoverTriggerEl));
}

/**
 * Adds modal subtitles, using aligned label/value rows when newLine is true.
 * Values are plain text or explicitly constructed jQuery elements.
 */
function generateModalSubtitles(modalSelector, subtitleList, newLine = false) {
    const subtitles = $("<div>").addClass("modal-subtitle fw-normal fs-6 text-wrap text-break");
    if (newLine) subtitles.addClass("modal-subtitle-rows mt-2");
    Object.entries(subtitleList).forEach(([label, value], index) => {
        if (!newLine && index > 0) subtitles.append(", ");
        subtitles.append($("<span>").addClass("text-body-secondary").text(label + (newLine ? "" : ": ")));
        const valueSpan = $("<span>").addClass("user-select-all");
        if (value instanceof jQuery) valueSpan.append(value);
        else valueSpan.text(value);
        subtitles.append(valueSpan);
    });
    $(`${modalSelector} .modal-subtitle`).remove();
    $(`${modalSelector} .modal-title`).append(subtitles);
}

/**
 * Trigger a button 'click' event if the 'enter' key is pressed inside an DOM element. Useful to trigger the 'confirmed'
 * button inside a simple form.
 *
 * @param {string} selector - The selector to the element to be listened for an 'enter' key press
 * @param {string} buttonSelector - The selector specifying the button to be clicked
 */
function triggerButtonByEnter(selector, buttonSelector) {
    $(selector).on("keydown", function(e) {
        if (e.key === "Enter") {
            e.preventDefault();
            $(buttonSelector).filter(":enabled").trigger("click");
        }
    });
}

/**
 * Get data from a DataTable row.
 *
 * @param {object} dataTable - DataTables object to get the data from
 * @param {object} element - DOM Element that is a child of the row we want to get the data from
 */
function getDataFromDataTableRow(dataTable, element) {
    const row = $(element).closest('tr');
    return dataTable.row(row).data();
}

/**
 * Replace HTML entities with their characters, e.g., '&lt' with '<';
 *
 * @param {string} str - A string
 * @returns The decoded string
 */
function decodeHtmlEntities(str) {
    const textArea = document.createElement('textarea');
    textArea.innerHTML = str;
    return textArea.value;
}

/**
 * Replace in HTML reserved characters with their HTML entities, e.g., '<' with '&lt';
 *
 * @param {string} str - A string
 * @returns The encoded string
 */
function encodeHtmlEntities(str) {
    const textArea = document.createElement('textarea');
    textArea.textContent = str;
    return textArea.innerHTML;
}

/**
 * Format bytes as human-readable text.
 * From https://stackoverflow.com/a/18650828/1278769
 *
 * @param {number} bytes - Number of bytes.
 * @param {number} decimals - Number of decimal places to display.
 * @returns Formatted string.
 */
function humanReadableByteCount(bytes, decimals = 2) {
    if (!+bytes) return '0 Bytes'
    const k = 1000
    const dm = decimals < 0 ? 0 : decimals
    const sizes = ['Bytes', 'kB', 'MB', 'GB', 'TB', 'PB', 'EB', 'ZB', 'YB']
    const i = Math.floor(Math.log(bytes) / Math.log(k))
    return `${parseFloat((bytes / Math.pow(k, i)).toFixed(dm))} ${sizes[i]}`
}

/**
 * Returns a string with the current quotas as set in the JATOS configuration.
 */
function getCurrentQuotasAsString() {
    return `Current quotas are:
            max. result data size: ${humanReadableByteCount(window.common.resultDataMaxSize)},
            max. result file size: ${humanReadableByteCount(window.common.resultUploadsMaxFileSize)},
            max. size of all result files per study run: ${humanReadableByteCount(window.common.resultUploadsLimitPerStudyRun)}.
            `;
}
