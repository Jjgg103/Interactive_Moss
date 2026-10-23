package com.mycompany.interactive_moss;

import com.mycompany.interactive_moss.Python_Scripts.GraficoAjuste;
import com.mycompany.interactive_moss.Python_Scripts.GraficoSolapamiento;
import com.mycompany.interactive_moss.Python_Scripts.VerificarEspectro;
import com.mycompany.interactive_moss.Python_Scripts.VerificarEspectro.FaseRefinada;
import com.mycompany.interactive_moss.Python_Scripts.VerificarEspectro.Refinamiento;
import com.mycompany.interactive_moss.Python_Scripts.VerificarEspectro.SitioRefinado;
import java.awt.BorderLayout;
import java.util.ArrayList;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.BoxLayout;
import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.JInternalFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTable;
import javax.swing.table.DefaultTableModel;

/**
 * Resultado del refinamiento con Nexus de un candidato de la verificación: el espectro con el
 * ajuste completo (con saturación y forma real de las líneas) y la curva de cada fase sola, la
 * fracción del elemento en cada fase y los parámetros refinados de cada sitio con su error.
 *
 * Con varios candidatos (comparación), arriba la tabla con su orden según el ajuste completo y
 * abajo el refinamiento del elegido.
 */
public class VentanaRefinamiento extends JInternalFrame {

    public VentanaRefinamiento(String titulo, Refinamiento r) {
        super("Refinamiento (Nexus): " + titulo, true, true, true, true);
        add(panel(r), BorderLayout.CENTER);
    }

    public VentanaRefinamiento(String titulo, List<VerificarEspectro.Candidato> candidatos) {
        super("Comparación con Nexus: " + titulo, true, true, true, true);
        DefaultTableModel modelo = new DefaultTableModel(new Object[] {"#", "Materiales", "Prob. relativa", "ΔBIC",
            "χ² reducido", "χ² huellas", "Explica"}, 0) {
            @Override public boolean isCellEditable(int fila, int columna) { return false; }
        };
        for (VerificarEspectro.Candidato c : candidatos) {
            modelo.addRow(new Object[] {c.numero(), String.join(" + ", c.materiales()),
                String.format("%.0f %%", 100 * c.probabilidad()),
                Double.isNaN(c.deltaBic()) ? "(explica menos)" : String.format("%.1f", c.deltaBic()),
                String.format("%.3f", c.chi2Reducido()), String.format("%.1f", c.chi2Huellas()),
                c.explicados() + " comp."});
        }
        JTable tabla = new JTable(modelo);
        tabla.setSelectionMode(javax.swing.ListSelectionModel.SINGLE_SELECTION);
        tabla.getColumnModel().getColumn(0).setMaxWidth(28);
        tabla.getColumnModel().getColumn(1).setPreferredWidth(220);
        JScrollPane scroll = new JScrollPane(tabla);
        scroll.setPreferredSize(new java.awt.Dimension(600, 90));
        JLabel nota = new JLabel("<html>Cada candidato refinado con Nexus. Primero los que explican más componentes; entre "
                + "ellos, el BIC del ajuste completo con el χ² de los datos, el de la distancia a las huellas y el número de "
                + "parámetros. Probabilidad relativa: exp(−ΔBIC/2), normalizada.</html>");
        JPanel arriba = new JPanel(new BorderLayout(4, 4));
        arriba.setBorder(BorderFactory.createEmptyBorder(6, 8, 4, 8));
        arriba.add(nota, BorderLayout.NORTH);
        arriba.add(scroll, BorderLayout.CENTER);
        JPanel detalle = new JPanel(new BorderLayout());
        tabla.getSelectionModel().addListSelectionListener(e -> {
            int fila = tabla.getSelectedRow();
            if (e.getValueIsAdjusting() || fila < 0) return;
            detalle.removeAll();
            detalle.add(panel(candidatos.get(fila).refinamiento()), BorderLayout.CENTER);
            detalle.revalidate();
            detalle.repaint();
        });
        add(arriba, BorderLayout.NORTH);
        add(detalle, BorderLayout.CENTER);
        tabla.setRowSelectionInterval(0, 0);
    }

    // El refinamiento de un candidato: gráfico arriba, notas y tablas abajo
    private static JSplitPane panel(Refinamiento r) {

        // El gráfico de la verificación, con las curvas de las fases en lugar de los componentes
        GraficoAjuste grafico = new GraficoAjuste();
        VerificarEspectro.Modelo modelo = new VerificarEspectro.Modelo(0, r.chi2Reducido(), "", "", r.datos(),
                r.ajuste(), r.curvas(), List.of(), List.of());
        grafico.setModelo(r.velocidades(), modelo, 1.0);

        DefaultTableModel fases = tabla(new Object[] {"", "Fase", "Material de Nexus", "Elemento en la fase (%)",
                "Espesor (nm)", "f Lamb-Mössbauer", "Composición"});
        DefaultTableModel sitios = tabla(new Object[] {"", "Fase", "Componente", "Tipo", "IS (mm/s)",
                "QS / 2ε (mm/s)", "B (T)", "Ensanchamiento (Γ₀)", "Peso"});
        boolean aproximada = false, espesorIndeterminado = false;
        for (int j = 0; j < r.fases().size(); j++) {
            FaseRefinada f = r.fases().get(j);
            Icon icono = GraficoSolapamiento.icono(GraficoAjuste.colorComponente(j), 12);
            aproximada |= !f.composicionFiable();
            espesorIndeterminado |= f.sEspesor() > f.espesor();
            fases.addRow(new Object[] {icono, f.nombre(), f.materialNexus(),
                conError(100 * f.fraccion(), 100 * f.sFraccion(), 1),
                conError(f.espesor(), f.sEspesor(), 0) + (f.sEspesor() > f.espesor() ? " (indeterminado)" : ""),
                String.format("%.3f", f.lambMoessbauer()), f.composicionFiable() ? "real" : "genérica"});
            for (SitioRefinado s : f.sitios()) {
                sitios.addRow(new Object[] {icono, f.nombre(), s.componente() + 1, s.tipo(),
                    conError(s.isomerShift(), s.sIsomerShift(), 3), conError(s.qs(), s.sQs(), 3),
                    conError(s.campo(), s.sCampo(), 2), conError(s.ensanchamiento(), s.sEnsanchamiento(), 2),
                    String.format("%.3f", s.peso())});
            }
        }

        List<String> notas = new ArrayList<>();
        notas.add(String.format("χ² reducido %.3f con %d parámetros (ajuste de %.1f s). Velocidad real: k = %.4f, "
                + "referencia δ = %+.3f mm/s; temperatura %.0f K.", r.chi2Reducido(), r.parametros(), r.segundos(),
                r.escala(), r.referencia(), r.temperatura()));
        notas.add("La fracción del elemento sale del espesor de cada capa (con su factor de Lamb-Mössbauer y su "
                + "densidad de núcleos), no del área: tiene en cuenta la saturación y los distintos factores f.");
        if (aproximada) {
            notas.add("⚠ Las fases con composición «genérica» (sin identificar, o sin fórmula y densidad en la huella) "
                    + "usan un óxido genérico del isótopo: su fracción es aproximada.");
        }
        if (espesorIndeterminado) {
            notas.add("⚠ Algún espesor tiene un error mayor que su valor: los datos no lo determinan "
                    + "(correlación con la escala y el ensanchamiento).");
        }
        JLabel lblNotas = new JLabel("<html>" + String.join("<br>", notas) + "</html>");

        JPanel abajo = new JPanel();
        abajo.setLayout(new BoxLayout(abajo, BoxLayout.Y_AXIS));
        abajo.setBorder(BorderFactory.createEmptyBorder(4, 8, 6, 8));
        for (JComponent c : new JComponent[] {lblNotas, titulo("Fases"), scroll(fases, 85), titulo("Sitios"), scroll(sitios, 95)}) {
            c.setAlignmentX(0f);
            abajo.add(c);
        }
        JSplitPane division = new JSplitPane(JSplitPane.VERTICAL_SPLIT, grafico, abajo);
        division.setResizeWeight(0.6);
        return division;
    }

    private static DefaultTableModel tabla(Object[] columnas) {
        return new DefaultTableModel(columnas, 0) {
            @Override public boolean isCellEditable(int fila, int columna) { return false; }
            @Override public Class<?> getColumnClass(int columna) { return columna == 0 ? Icon.class : Object.class; }
        };
    }

    private static JScrollPane scroll(DefaultTableModel modelo, int alto) {
        JTable t = new JTable(modelo);
        t.getColumnModel().getColumn(0).setMaxWidth(24);
        t.setRowSelectionAllowed(false);
        JScrollPane s = new JScrollPane(t);
        s.setPreferredSize(new java.awt.Dimension(600, alto));
        return s;
    }

    private static JLabel titulo(String texto) {
        JLabel l = new JLabel(texto);
        l.setFont(l.getFont().deriveFont(java.awt.Font.BOLD, l.getFont().getSize() - 1f));
        return l;
    }

    private static String conError(double valor, double error, int decimales) {
        if (Double.isNaN(valor)) return "";
        if (Double.isNaN(error)) return String.format("%." + decimales + "f (fijo)", valor);
        return String.format("%." + decimales + "f ± %." + decimales + "f", valor, error);
    }
}
