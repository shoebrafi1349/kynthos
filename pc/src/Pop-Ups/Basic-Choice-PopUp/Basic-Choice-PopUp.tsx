import { PopupProps } from "../../types/popup";
import { Modal } from "../Modal/Modal";
import { render } from "solid-js/web";
import { closeDialog, handleDialogEsc, openDialog } from "../../helpers/dialogKeys";

export default function createBasicChoicePopup(props: PopupProps) {
    const container = document.createElement("div");
    document.body.appendChild(container);

    // Esc cancels this popup and never reaches a drawer or dialog underneath (it is on top of the stack).
    const dialogId = openDialog();
    const onKey = (e: KeyboardEvent) => handleDialogEsc(e, dialogId, () => cancel());
    window.addEventListener("keydown", onKey);

    const destroy = () => {
        window.removeEventListener("keydown", onKey);
        closeDialog(dialogId);
        render(() => null, container);
        container.remove();
    };

    const cancel = () => {
        props.cancelAction?.();
        destroy();
    }

    render(
        () => (
            <Modal
                {...props}
                onConfirm={async () => props.action?.()}
                onClose={destroy}
                cancelAction={cancel}
                disabledConfirm={props.disabledConfirm}
             />
        ),
        container
    );
}