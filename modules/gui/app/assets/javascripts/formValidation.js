export { clear, show, validate }

function clear(form) {
    $(`${form} input, ${form} select, ${form} textarea`).removeClass("is-valid").removeClass("is-invalid");
    $(`${form} .invalid-feedback`).remove();
}

function show(form, errors) {
    clear(form);
    for (const [name, messages] of Object.entries(errors)) {
        const input = $(`${form} [name="${name}"]`);
        for (const message of messages) showError(input, message);
    }
}

// Use with novalidate forms to show native and custom validation messages inline.
function validate(form) {
    clear(form);
    let firstInvalid;
    for (const field of $(form)[0].elements) {
        if (!field.willValidate) continue;
        const blank = field.required && ["text", "textarea", "search", "tel", "email", "url"].includes(field.type)
            && !field.value.trim();
        if (field.validity.valid && !blank) continue;
        const input = $(field);
        input.parents("details").prop("open", true);
        showError(input, field.validationMessage || "Please fill in this field.");
        firstInvalid ??= field;
    }
    firstInvalid?.focus();
    return !firstInvalid;
}

function showError(input, message) {
    input.addClass("is-invalid");
    const feedback = $('<div class="invalid-feedback">').text(message);
    const group = input.parents(".input-group");
    if (group.length) group.append(feedback);
    else input.after(feedback);
}
