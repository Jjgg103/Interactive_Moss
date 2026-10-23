package com.mycompany.interactive_moss;

import java.awt.Component;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.swing.BorderFactory;
import javax.swing.ButtonGroup;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JRadioButton;
import javax.swing.JTextField;
import javax.swing.filechooser.FileNameExtensionFilter;

/**
 * Datos experimentales de un espectro cargado, para la verificación. Cada dato que el usuario
 * no conozca se marca como «libre» y el motor lo ajusta. La calibración de velocidad de un
 * espectro por canal es la excepción: si se dejara libre, B, QS e IS escalarían con ella y
 * cualquier material podría encajar.
 */
public class PanelDatosExperimentales extends JPanel {
    /** Referencia del IS: lo que hay que sumar al IS medido para tenerlo respecto al α-Fe (mm/s). */
    private record Referencia(String nombre, double valor) {
        @Override public String toString() { return nombre; }
    }
    // Desplazamiento isomérico del α-Fe respecto a fuentes de ⁵⁷Co habituales (valores de
    // bibliografía, a temperatura ambiente)
    private static final Referencia[] REFERENCIAS = {
        new Referencia("α-Fe", 0.0),
        new Referencia("Fuente ⁵⁷Co en Rh (+0.114)", 0.114),
        new Referencia("Fuente ⁵⁷Co en Pd (+0.185)", 0.185),
        new Referencia("Fuente ⁵⁷Co en Cu (+0.226)", 0.226),
        new Referencia("Otra (valor)", Double.NaN),
    };

    private final File carpeta;
    private final boolean porCanal;

    private final JRadioButton calAlfaFe = new JRadioButton("Espectro de α-Fe", true);
    private final JRadioButton calRecoil = new JRadioButton("Calibración de Recoil (.cal)");
    private final JRadioButton calVmax = new JRadioButton("Velocidad máxima");
    private final JLabel lblAlfaFe = new JLabel("(sin elegir)");
    private final JLabel lblRecoil = new JLabel("(sin elegir)");
    private final JButton botonAlfaFe = new JButton("...");
    private final JButton botonRecoil = new JButton("...");
    private final JTextField txtVmax = campo("10.0");
    private final JTextField txtPlegado = campo("255.5");
    private final JCheckBox librePlegado = new JCheckBox("libre", true);
    private File archivoAlfaFe, archivoRecoil;

    private final JComboBox<Referencia> comboReferencia = new JComboBox<>(REFERENCIAS);
    private final JTextField txtReferencia = campo("0.0");
    private final JCheckBox libreReferencia = new JCheckBox("libre");
    private final JLabel lblReferenciaCal = new JLabel("α-Fe (lo fija la calibración)");

    private final JTextField txtAnchura = campo("0.20");
    private final JCheckBox libreAnchura = new JCheckBox("libre", true);
    private final JLabel lblAnchuraCal = new JLabel(" ");
    private final JTextField txtPendiente = campo("0.0");
    private final JCheckBox librePendiente = new JCheckBox("libre", true);

    public PanelDatosExperimentales(File espectro, boolean porCanal) {
        super(new GridBagLayout());
        this.carpeta = espectro.getParentFile();
        this.porCanal = porCanal;
        setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        GridBagConstraints g = new GridBagConstraints();
        g.gridx = 0;
        g.gridy = 0;
        g.anchor = GridBagConstraints.WEST;
        g.fill = GridBagConstraints.HORIZONTAL;
        g.weightx = 1;
        g.insets = new Insets(2, 0, 2, 0);

        titulo(g, "Datos experimentales");
        nota(g, "Lo que no se conozca, márquelo como «libre»: se ajusta con los datos.");

        // ---- Calibración de velocidad
        titulo(g, "Calibración de velocidad");
        if (porCanal) {
            nota(g, "El espectro está por canal. La escala de velocidad no puede ser libre: "
                    + "B, QS e IS escalan con ella.");
            ButtonGroup grupo = new ButtonGroup();
            grupo.add(calAlfaFe);
            grupo.add(calRecoil);
            grupo.add(calVmax);
            calAlfaFe.setToolTipText("Espectro de una lámina de α-Fe por canal, medido con el mismo transductor "
                    + "(recomendado: corrige la no linealidad)");
            calRecoil.setToolTipText("Archivo .cal de Recoil (solo su parte lineal)");
            calVmax.setToolTipText("Velocidad máxima de la onda triangular, si no hay calibración");
            fila(g, calAlfaFe);
            fila(g, sangria(lblAlfaFe, botonAlfaFe));
            fila(g, calRecoil);
            fila(g, sangria(lblRecoil, botonRecoil));
            fila(g, calVmax);
            fila(g, sangria(txtVmax, new JLabel("mm/s")));
            fila(g, sangria(new JLabel("Plegado (canal del pico)")));
            fila(g, sangria(txtPlegado, librePlegado));
            botonAlfaFe.addActionListener(e -> elegirAlfaFe());
            botonRecoil.addActionListener(e -> elegirRecoil());
            // Propone el .cal si en la carpeta del espectro hay uno solo
            File[] cals = carpeta == null ? null : carpeta.listFiles((d, n) -> n.toLowerCase().endsWith(".cal"));
            if (cals != null && cals.length == 1) {
                archivoRecoil = cals[0];
                lblRecoil.setText(cals[0].getName());
            }
            for (JRadioButton b : new JRadioButton[] {calAlfaFe, calRecoil, calVmax}) b.addActionListener(e -> actualizar());
            libreLigado(librePlegado, txtPlegado);
        } else {
            nota(g, "El archivo ya trae la velocidad.");
        }

        // ---- Referencia del IS
        titulo(g, "Referencia del IS");
        fila(g, lblReferenciaCal);
        fila(g, comboReferencia);
        fila(g, sangria(txtReferencia, new JLabel("mm/s"), libreReferencia));
        libreReferencia.setToolTipText("Busca el desplazamiento común de todos los IS que mejor encaja con la biblioteca");
        comboReferencia.addActionListener(e -> {
            Referencia r = (Referencia) comboReferencia.getSelectedItem();
            if (r != null && !Double.isNaN(r.valor())) txtReferencia.setText(String.format(Locale.ROOT, "%.3f", r.valor()));
            actualizar();
        });
        libreReferencia.addActionListener(e -> actualizar());

        // ---- Líneas y línea base
        titulo(g, "Líneas");
        fila(g, new JLabel("Anchura mínima de las líneas"));
        fila(g, sangria(txtAnchura, new JLabel("mm/s"), libreAnchura));
        fila(g, sangria(lblAnchuraCal));
        fila(g, new JLabel("Pendiente de la línea base"));
        fila(g, sangria(txtPendiente, new JLabel("por mm/s"), librePendiente));
        txtAnchura.setToolTipText("Ninguna línea será más estrecha (la del equipo: fuente y detector)");
        txtPendiente.setToolTipText("0 si el espectro está bien plegado y normalizado");
        libreLigado(libreAnchura, txtAnchura);
        libreLigado(librePendiente, txtPendiente);

        // Relleno para que todo quede arriba
        g.weighty = 1;
        add(new JLabel(), g);
        actualizar();
    }

    /**
     * Argumentos del motor para "verificar". Si falta un archivo de calibración lo pide; lanza
     * IllegalArgumentException con un mensaje para el usuario si falta un dato o no es un número.
     */
    public List<String> argumentos() {
        List<String> a = new ArrayList<>();
        boolean referenciaPorCalibracion = false;
        if (porCanal) {
            if (calAlfaFe.isSelected()) {
                if (archivoAlfaFe == null && !elegirAlfaFe()) throw new IllegalArgumentException("Elija el espectro de α-Fe.");
                a.addAll(List.of("--calibracion-alfa-fe", archivoAlfaFe.getAbsolutePath()));
                referenciaPorCalibracion = true;
            } else if (calRecoil.isSelected()) {
                if (archivoRecoil == null && !elegirRecoil()) throw new IllegalArgumentException("Elija el archivo .cal.");
                a.addAll(List.of("--calibracion", archivoRecoil.getAbsolutePath()));
                referenciaPorCalibracion = true;
            } else {
                double vmax = numero(txtVmax, "Velocidad máxima");
                if (vmax <= 0) throw new IllegalArgumentException("La velocidad máxima debe ser positiva.");
                a.addAll(List.of("--velocidad-max", texto(vmax)));
                if (!libre(librePlegado)) a.addAll(List.of("--plegado", texto(numero(txtPlegado, "Plegado"))));
            }
        }
        if (!referenciaPorCalibracion) {
            if (libre(libreReferencia)) a.add("--referencia-is-libre");
            else a.addAll(List.of("--referencia-is", texto(numero(txtReferencia, "Referencia del IS"))));
        }
        if (!libre(libreAnchura)) {
            double anchura = numero(txtAnchura, "Anchura mínima");
            if (anchura <= 0) throw new IllegalArgumentException("La anchura mínima debe ser positiva.");
            a.addAll(List.of("--anchura-min", texto(anchura)));
        }
        if (!libre(librePendiente)) a.addAll(List.of("--pendiente", texto(numero(txtPendiente, "Pendiente"))));
        return a;
    }

    /** Lo que ajustó el motor, para mostrarlo junto al dato: anchura de las líneas del α-Fe de calibración. */
    public void setAnchuraCalibracion(String anchura) {
        lblAnchuraCal.setText(anchura == null ? " " : "<html><small>α-Fe de calibración: Γ = " + anchura + " mm/s</small></html>");
    }

    /** Descripción corta de la calibración elegida. */
    public String descripcionCalibracion() {
        if (!porCanal) return "velocidad del archivo";
        if (calAlfaFe.isSelected()) return "α-Fe " + (archivoAlfaFe == null ? "" : archivoAlfaFe.getName());
        if (calRecoil.isSelected()) return "Recoil " + (archivoRecoil == null ? "" : archivoRecoil.getName());
        return "velocidad máxima " + txtVmax.getText() + " mm/s";
    }

    private boolean libre(JCheckBox c) {
        return c.isSelected();
    }

    private void actualizar() {
        boolean porCalibracion = porCanal && (calAlfaFe.isSelected() || calRecoil.isSelected());
        lblReferenciaCal.setVisible(porCalibracion);
        comboReferencia.setVisible(!porCalibracion);
        txtReferencia.getParent().setVisible(!porCalibracion);
        Referencia r = (Referencia) comboReferencia.getSelectedItem();
        boolean otra = r != null && Double.isNaN(r.valor());
        comboReferencia.setEnabled(!libreReferencia.isSelected());
        txtReferencia.setEnabled(!libreReferencia.isSelected() && otra);
        if (porCanal) {
            botonAlfaFe.setEnabled(calAlfaFe.isSelected());
            botonRecoil.setEnabled(calRecoil.isSelected());
            txtVmax.setEnabled(calVmax.isSelected());
            libreLigado(librePlegado, txtPlegado);
            librePlegado.setEnabled(calVmax.isSelected());
            txtPlegado.setEnabled(calVmax.isSelected() && !librePlegado.isSelected());
        }
        revalidate();
    }

    private boolean elegirAlfaFe() {
        File f = elegir("Espectro de α-Fe por canal (calibración)", archivoAlfaFe,
                new FileNameExtensionFilter("Espectros (*.txt)", "txt"));
        if (f == null) return false;
        archivoAlfaFe = f;
        lblAlfaFe.setText(f.getName());
        lblAlfaFe.setToolTipText(f.getAbsolutePath());
        return true;
    }

    private boolean elegirRecoil() {
        File f = elegir("Calibración de Recoil", archivoRecoil, new FileNameExtensionFilter("Calibración de Recoil (*.cal)", "cal"));
        if (f == null) return false;
        archivoRecoil = f;
        lblRecoil.setText(f.getName());
        lblRecoil.setToolTipText(f.getAbsolutePath());
        return true;
    }

    private File elegir(String tituloDialogo, File actual, FileNameExtensionFilter filtro) {
        JFileChooser selector = new JFileChooser(actual != null ? actual.getParentFile() : carpeta);
        selector.setDialogTitle(tituloDialogo);
        selector.setFileFilter(filtro);
        if (actual != null) selector.setSelectedFile(actual);
        return selector.showOpenDialog(this) == JFileChooser.APPROVE_OPTION ? selector.getSelectedFile() : null;
    }

    private void libreLigado(JCheckBox libre, JTextField campo) {
        campo.setEnabled(!libre.isSelected());
        if (libre.getActionListeners().length == 0) {
            libre.addActionListener(e -> {
                campo.setEnabled(!libre.isSelected());
                actualizar();
            });
        }
    }

    private static double numero(JTextField campo, String nombre) {
        try {
            return Double.parseDouble(campo.getText().trim().replace(',', '.'));
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException(nombre + ": «" + campo.getText() + "» no es un número.");
        }
    }

    private static String texto(double valor) {
        return String.format(Locale.ROOT, "%.6g", valor);
    }

    private static JTextField campo(String valor) {
        JTextField t = new JTextField(valor, 5);
        t.setHorizontalAlignment(JTextField.RIGHT);
        return t;
    }

    private void titulo(GridBagConstraints g, String texto) {
        JLabel l = new JLabel(texto);
        l.setFont(l.getFont().deriveFont(java.awt.Font.BOLD));
        Insets antes = g.insets;
        g.insets = new Insets(g.gridy == 0 ? 0 : 10, 0, 2, 0);
        fila(g, l);
        g.insets = antes;
    }

    private void nota(GridBagConstraints g, String texto) {
        fila(g, new JLabel("<html><div style='width:210px'><small>" + texto + "</small></div></html>"));
    }

    private void fila(GridBagConstraints g, Component c) {
        add(c, g);
        g.gridy++;
    }

    private static JPanel sangria(Component... componentes) {
        JPanel p = new JPanel(new java.awt.FlowLayout(java.awt.FlowLayout.LEFT, 4, 0));
        p.setBorder(BorderFactory.createEmptyBorder(0, 18, 0, 0));
        for (Component c : componentes) p.add(c);
        return p;
    }
}
