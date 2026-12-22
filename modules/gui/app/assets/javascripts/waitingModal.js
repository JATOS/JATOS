export { show, hide, updateProgress }

import * as FileSystemAccess from "fileSystemAccess";
import * as Helpers from "helpers";

// The waiting modal might be shown multiple times, so we have an array with all timeouts and when we hide the modal we
// clear them all. We are using timeouts because Bootstrap's 'data-bs-delay' attribute didn't seem to work.
let timeouts = [];
let clearRecovery;

/*
 * Shows the waiting modal after 2 secs of waiting
 *
 * @param {boolean} cancelable - Show the cancel button. So far the cancel button only aborts file downloads done by
 *                               fileSystemAccess.js
 * @param {string} heading - Optional description of the current operation.
 */
function show(cancelable = false, heading) {
    // jQuery also calls show directly as beforeSend with the request and its settings.
    $('#waitingModalHeading').text(typeof heading === "string" ? heading : "Working...");
    $('#waitingModalProgress').addClass("d-none").empty();
    const isCancelable = typeof cancelable === 'boolean' && cancelable === true;
    $('#waitingModalCancel').toggleClass("d-none", !isCancelable);

    hide(); // First hide an 'old' waiting modal
    if (!isCancelable) clearRecovery = Helpers.scheduleModalRecovery($('#waitingModal'));

    // We have to remove any event handler originating in the hide function
    $('#waitingModal').off('shown.bs.modal');

    // I couldn't get 'data-bs-delay' working and therefore I'm using 'setTimeout'
    timeouts.push(setTimeout(function() { $('#waitingModal').modal('show') }, 2000));
}

function updateProgress(amount) {
    $('#waitingModalProgress').text(amount + " downloaded").removeClass("d-none");
}

/*
 * Hides the waiting modal and clear all timeouts
 */
function hide() {
    clearRecovery?.();
    clearRecovery = undefined;
    for (let i = 0; i < timeouts.length; i++) {
        clearTimeout(timeouts[i]);
    }
    timeouts = [];

    $('#waitingModal').modal('hide');
    // We also have to deal with the Modals that are in the process of being shown
    $('#waitingModal').one('shown.bs.modal', () => $('#waitingModal').modal('hide'));
}

$('#waitingModalCancel').click(() => {
    FileSystemAccess.abortFileDownload();
    hide();
});
