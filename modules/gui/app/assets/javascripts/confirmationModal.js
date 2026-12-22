/*
 * Shows a confirmation Modal. Uses Bootstrap and jQuery.
 */

export { show }

import * as Helpers from "helpers";
import * as Alerts from "alerts";

const alerts = new Alerts.Named("confirmation-modal");
$("#confirmationModal").on('hide.bs.modal', alerts.hideAll);

// With pendingText, action must return a promise or jQuery request. Otherwise the dialog closes before action runs.
function show({
        title = "This is a title",
        text = "",
        btnText = "xxx",
        btnClass = "btn-outline-danger",
        pendingText,
        closeOnError = false,
        redirectUrl,
        safetyCheck = false,
        safetyCheckClass = "form-danger",
        action }) {
    $('#confirmationModal .modal-title').text(title);
    $('#confirmationModalText').html(text);
    $('#confirmationModalSafetyCheck').toggleClass("d-none", !safetyCheck);
    $('#confirmationModalSafetyCheckbox').prop('checked', false);
    if (safetyCheckClass) $('#confirmationModalSafetyCheckbox').parent().addClass(safetyCheckClass);
    const confirmButton = $('#confirmationModalConfirmed');
    confirmButton.text(btnText).attr('class', 'btn').addClass(btnClass);
    $('#confirmationModal').modal('show');
    confirmButton.off('click').on('click', function() {
        if (confirmButton.prop("disabled")) return;
        const safetyChecked = $('#confirmationModalSafetyCheckbox').prop('checked');
        if (safetyCheck && !safetyChecked) {
            alerts.error("You can only proceed if the checkbox is checked.", 10000, true);
            return;
        }
        if (!pendingText) {
            $('#confirmationModal').modal('hide');
            action();
            return;
        }
        alerts.hideAll();
        const request = action();
        if (typeof request?.then !== "function") {
            throw new TypeError("Confirmation actions with pendingText must return a promise or jQuery request.");
        }
        const finish = Helpers.modalPending(confirmButton, pendingText);
        Promise.resolve(request).then(result => {
            finish();
            Helpers.hideModal($('#confirmationModal'), redirectUrl?.(result));
        }, () => {
            finish();
            if (closeOnError) Helpers.hideModal($('#confirmationModal'));
        });
    });
}