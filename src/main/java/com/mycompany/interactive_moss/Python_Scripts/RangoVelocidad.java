package com.mycompany.interactive_moss.Python_Scripts;

import java.awt.Component;
import java.awt.GridLayout;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JTextField;

/**
 * Intervalo de velocidades (eje X), en mm/s, con un diálogo para cambiarlo. Lo usa la ventana
 * de solapamiento; las ventanas de simulación tienen su panel «Velocidad» (ControlesVelocidad).
 */
public class RangoVelocidad {
    private double minimo;
    private double maximo;

    public RangoVelocidad() {
        this(-10.0, 10.0);
    }

    public RangoVelocidad(double minimo, double maximo) {
        this.minimo = minimo;
        this.maximo = maximo;
    }

    public double getMinimo() { return minimo; }
    public double getMaximo() { return maximo; }

    // Texto para el botón, p. ej. "Eje X: -10.00 a 10.00 mm/s"
    public String descripcion() {
        return String.format("Eje X: %.2f a %.2f mm/s", minimo, maximo);
    }

    // Pide el nuevo intervalo; devuelve true si el usuario lo cambió
    public boolean mostrarDialogo(Component parent) {
        JPanel panelEntrada = new JPanel(new GridLayout(0, 2, 10, 10));
        JTextField txtMinimo = new JTextField(String.valueOf(minimo));
        JTextField txtMaximo = new JTextField(String.valueOf(maximo));
        panelEntrada.add(new JLabel("Velocidad mínima (mm/s):")); panelEntrada.add(txtMinimo);
        panelEntrada.add(new JLabel("Velocidad máxima (mm/s):")); panelEntrada.add(txtMaximo);

        while (true) {
            int resultado = JOptionPane.showConfirmDialog(parent, panelEntrada,
                    "Rango del eje X", JOptionPane.OK_CANCEL_OPTION, JOptionPane.PLAIN_MESSAGE);
            if (resultado != JOptionPane.OK_OPTION) {
                return false;
            }
            try {
                // Se acepta también la coma decimal
                double nuevoMinimo = Double.parseDouble(txtMinimo.getText().trim().replace(',', '.'));
                double nuevoMaximo = Double.parseDouble(txtMaximo.getText().trim().replace(',', '.'));
                if (!Double.isFinite(nuevoMinimo) || !Double.isFinite(nuevoMaximo) || nuevoMinimo >= nuevoMaximo) {
                    JOptionPane.showMessageDialog(parent,
                        "La velocidad mínima debe ser menor que la máxima.",
                        "Rango no válido", JOptionPane.ERROR_MESSAGE);
                    continue;
                }
                boolean cambiado = nuevoMinimo != minimo || nuevoMaximo != maximo;
                minimo = nuevoMinimo;
                maximo = nuevoMaximo;
                return cambiado;
            } catch (NumberFormatException ex) {
                JOptionPane.showMessageDialog(parent,
                    "Error: Ingrese solo valores numéricos válidos.",
                    "Error de Formato", JOptionPane.ERROR_MESSAGE);
            }
        }
    }
}
