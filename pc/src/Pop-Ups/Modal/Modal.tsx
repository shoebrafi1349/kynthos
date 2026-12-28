import { createSignal, Show, } from "solid-js";
import { X, AlertCircle, AlertTriangle, CheckCircle2, Info } from "lucide-solid";
import Button from "../../components/UI/Button/Button";
import { ModalPopupProps } from "../../types/popup";
import { render } from "solid-js/web";


export function Modal<T extends unknown[]>(props: ModalPopupProps<T>) {
    const [isOpen, setIsOpen] = createSignal(true);

    function closePopup(): void;
    function closePopup(...args: T): void;
    function closePopup(...args: T) {
        setIsOpen(false);
        props.onClose?.(...args);
    }

    const handleConfirm = async () => {
        if (props.onConfirm) {
            await props.onConfirm();
        }
        closePopup();
    };

    const getIcon = () => {
        switch (props.variant) {
            case "warning":
                return <AlertTriangle size={24} color="var(--d-warn)" />;
            case "error":
                return <AlertCircle size={24} color="var(--d-bad)" />;
            case "success":
                return <CheckCircle2 size={24} color="var(--d-ok)" />;
            default:
                return <Info size={24} color="var(--d-shine)" />;
        }
    };

    if (!isOpen()) return null;

    return (
        <div class="kn-ask">
            <div class="kn-ask-box" role="dialog" aria-modal="true" aria-label={props.infoTitle}>
                <button
                    type="button"
                    class="kn-ask-x"
                    aria-label="Close"
                    onClick={(e) => {
                        e.preventDefault();
                        closePopup();
                    }}
                >
                    <X size={18} />
                </button>
                <div class="kn-ask-head">
                    {getIcon()}
                    <div>
                        <h3>{props.infoTitle}</h3>
                        <Show when={props.infoMessage}>
                            <p innerHTML={props.infoMessage!} />
                        </Show>
                    </div>
                </div>
                {props.children}
                <Show when={props.infoFooter}>
                    <p class="kn-ask-foot">{props.infoFooter}</p>
                </Show>
                <div class="kn-ask-acts">
                    <Button
                        id="popup-cancel-button"
                        onClick={() => {
                            props.cancelAction?.();
                            closePopup();
                        }}
                        label={props.cancelLabel || "Cancel"}
                        variant="glass"
                    />
                    <Button
                        id="popup-confirm-button"
                        onClick={handleConfirm}
                        label={props.confirmLabel || "Confirm"}
                        disabled={props.disabledConfirm ? props.disabledConfirm() : false}
                    />
                </div>
            </div>
        </div>
    );
}

export function createModal(props: Omit<Parameters<typeof Modal>[0], "onClose">) {
    const container = document.createElement("div");
    document.body.appendChild(container);

    const destroy = () => {
        render(() => null, container);
        container.remove();
    };

    render(() => <Modal {...props} onClose={destroy} />, container);
}