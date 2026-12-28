package app.kynthos.stream.ui;

import app.kynthos.stream.binding.input.GameInputDevice;

public interface GameGestures {
    void toggleKeyboard();

    default void showGameMenu(GameInputDevice device){};
}
