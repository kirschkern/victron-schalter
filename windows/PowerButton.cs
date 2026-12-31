using System;
using System.Drawing;
using System.Drawing.Drawing2D;
using System.Windows.Forms;

namespace VictronSchalter
{
    internal sealed class PowerButton : Button
    {
        private PhoenixMode mode;

        internal PowerButton()
        {
            BackColor = Color.FromArgb(48, 48, 48);
            FlatStyle = FlatStyle.Flat;
            AccessibleName = "Inverter umschalten";
            Cursor = Cursors.Hand;
        }

        internal void SetMode(PhoenixMode value)
        {
            mode = value;
            Invalidate();
        }

        protected override void OnPaint(PaintEventArgs e)
        {
            // Verlauf und weißes Power-Symbol wie in MainActivity.java und ic_switch_mark.xml.
            var graphics = e.Graphics;
            graphics.Clear(BackColor);
            graphics.SmoothingMode = SmoothingMode.AntiAlias;
            var diameter = Math.Min(Width, Height) - 6;
            var circle = new Rectangle((Width - diameter) / 2, (Height - diameter) / 2, diameter, diameter);
            bool active = mode == PhoenixMode.On || mode == PhoenixMode.Eco;
            var top = active ? Color.FromArgb(76, 164, 223) : Color.FromArgb(100, 100, 100);
            var bottom = active ? Color.FromArgb(125, 196, 189) : Color.FromArgb(73, 73, 73);
            using (var fill = new LinearGradientBrush(circle, top, bottom, LinearGradientMode.Vertical))
                graphics.FillEllipse(fill, circle);

            float scale = diameter / 132f;
            float x = Width / 2f;
            float y = Height / 2f;
            var ink = mode == PhoenixMode.Unknown ? Color.FromArgb(194, 194, 194) : Color.White;
            using (var stroke = new Pen(ink, 4.7f * scale) { StartCap = LineCap.Round, EndCap = LineCap.Round })
            {
                graphics.DrawArc(stroke, x - 21 * scale, y - 20 * scale, 42 * scale, 42 * scale, -45, 270);
                graphics.DrawLine(stroke, x, y - 24 * scale, x, y - 3 * scale);
            }

            if (Focused && ShowFocusCues)
            {
                using (var focus = new Pen(Color.White, 1) { DashStyle = DashStyle.Dot })
                {
                    circle.Inflate(2, 2);
                    graphics.DrawEllipse(focus, circle);
                }
            }
        }
    }
}
